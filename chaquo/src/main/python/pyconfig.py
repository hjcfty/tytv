# -*- coding: utf-8 -*-
"""py 配置脚本执行器：配置地址指向 .py 时，动态加载脚本生成配置 JSON。

约定（与常见的 ys 类配置生成脚本一致）：
  脚本按优先级提供 get_config() / config() / main() / run() 之一，
  或顶层变量 CONFIG；返回值 dict/list/tuple 自动转 JSON 字符串，
  str 原样返回，bytes 按 utf-8 解码，None 视为失败。

加载细节：
  * 模块名带路径+mtime+大小的哈希，脚本改过后模块名随之变化，
    重载配置不会命中旧模块，等于热更新；
  * 脚本所在目录在执行期间位于 sys.path 首位，脚本可 import 同目录模块，
    且 __file__ 是脚本的真实路径，靠 __file__ 扫描同目录文件夹的
    自动加载包（如 影视.py 扫 影视/py、jar/ 等）原样可跑；
  * 执行完摘掉 sys.path 注入与 sys.modules 里的临时模块，不留痕迹；
  * 不在脚本目录写 __pycache__，不污染用户文件夹。
"""
import hashlib
import importlib.util
import json
import os
import sys

_ENTRY_NAMES = ("get_config", "config", "main", "run")


def execute(path):
    """执行位于 path 的配置脚本，返回配置 JSON 字符串。失败抛异常由 Java 侧兜底。"""
    path = os.path.abspath(path)
    if not os.path.isfile(path):
        raise FileNotFoundError("py 配置文件不存在: {}".format(path))
    stat = os.stat(path)
    digest = hashlib.md5(
        "{}:{}:{}".format(path, stat.st_mtime_ns, stat.st_size).encode("utf-8")
    ).hexdigest()
    module_name = "ty_pyconfig_" + digest
    spec = importlib.util.spec_from_file_location(module_name, path)
    if spec is None or spec.loader is None:
        raise ImportError("无法加载 py 配置脚本: {}".format(path))
    module = importlib.util.module_from_spec(spec)
    directory = os.path.dirname(path)
    previous_no_bytecode = sys.dont_write_bytecode
    sys.dont_write_bytecode = True
    sys.modules[module_name] = module
    sys.path.insert(0, directory)
    try:
        spec.loader.exec_module(module)
        result = _pick_entry(module, path)
    finally:
        sys.dont_write_bytecode = previous_no_bytecode
        try:
            sys.path.remove(directory)
        except ValueError:
            pass
        sys.modules.pop(module_name, None)
    return _to_json(result, path)


def _pick_entry(module, path):
    for name in _ENTRY_NAMES:
        entry = getattr(module, name, None)
        if callable(entry):
            return entry()
    if hasattr(module, "CONFIG"):
        value = module.CONFIG
        return value() if callable(value) else value
    raise ValueError(
        "py 配置脚本没有可用入口（需 get_config/config/main/run 或 CONFIG）: {}".format(path)
    )


def _to_json(result, path):
    if result is None:
        raise ValueError("py 配置脚本返回为空: {}".format(path))
    if isinstance(result, (bytes, bytearray)):
        return bytes(result).decode("utf-8")
    if isinstance(result, str):
        return result
    if isinstance(result, (dict, list, tuple)):
        return json.dumps(result, ensure_ascii=False)
    raise TypeError(
        "py 配置脚本返回值类型不支持（{}），需 dict/list/str: {}".format(
            type(result).__name__, path
        )
    )
