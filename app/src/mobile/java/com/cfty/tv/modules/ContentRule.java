/* 清单处理器的纯匹配规则。内置类型的别名共享独占槽位，自定义类型按明确程度匹配。 */
package com.cfty.tv.modules;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

record ContentRule(String module, String id, String route, Set<String> types, Set<String> tags,
                   Set<String> extensions, Set<String> mimeTypes, boolean hostMusic) {
    static final Set<String> BUILTIN = Set.of("video", "music", "novel", "pics", "short", "article");

    ContentRule {
        types = new HashSet<>(types);
        types.add(key(id));
        if (hostMusic && (types.stream().anyMatch(t -> BUILTIN.contains(t) && !t.equals("music"))
                || !types.contains("music"))) throw new IllegalArgumentException("宿主音乐模式必须声明 music");
    }

    static String key(String value) {
        String s = value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
        if (s.startsWith("[") && s.endsWith("]")) s = s.substring(1, s.length() - 1);
        return switch (s) {
            case "听", "聽", "audio", "mp3" -> "music";
            case "书", "書", "说", "說" -> "novel";
            case "画", "畫", "图", "圖", "manga" -> "pics";
            case "短" -> "short";
            case "文" -> "article";
            case "视频" -> "video";
            default -> s;
        };
    }

    Set<String> exclusive() {
        Set<String> slots = new HashSet<>(types);
        for (String tag : tags) slots.add(key(tag));
        slots.retainAll(BUILTIN);
        return slots;
    }

    static String conflict(List<ContentRule> a, List<ContentRule> b) {
        for (ContentRule first : a) for (ContentRule other : b) {
            Set<String> overlap = first.exclusive();
            overlap.retainAll(other.exclusive());
            if (!overlap.isEmpty()) return overlap.iterator().next();
        }
        return "";
    }

    static ContentRule match(List<ContentRule> rules, String player, String labels, String url, String mime) {
        String type = key(player);
        String path = url == null ? "" : url.split("[?#]", 2)[0].toLowerCase(Locale.ROOT);
        String suffix = path.substring(path.lastIndexOf('.') + 1);
        String text = labels == null ? "" : labels.toLowerCase(Locale.ROOT);
        String format = mime == null ? "" : mime.split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
        ContentRule best = null;
        int score = 0;
        for (ContentRule rule : rules) {
            int rank = 0;
            if (!type.isEmpty()) {
                if (type.equalsIgnoreCase(rule.module + ":" + rule.id)) return rule;
                if (type.indexOf(':') >= 0) continue;
                if (type.equals(key(rule.id))) rank = 5;
                else if (rule.types.contains(type)) rank = 4;
            } else {
                for (String tag : rule.tags) if (text.contains("[" + tag + "]")) rank = 3;
                if (rank == 0 && rule.mimeTypes.contains(format)) rank = 2;
                if (rank == 0 && path.contains(".") && rule.extensions.contains(suffix)) rank = 1;
            }
            if (rank > score || (rank == score && best != null && rule.module.compareTo(best.module) < 0)) {
                best = rule;
                score = rank;
            }
        }
        return best;
    }
}
