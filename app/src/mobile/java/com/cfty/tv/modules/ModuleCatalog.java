package com.cfty.tv.modules;

import com.fongmi.android.tv.api.SiteApi;
import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.bean.Class;
import com.fongmi.android.tv.bean.Episode;
import com.fongmi.android.tv.bean.Filter;
import com.fongmi.android.tv.bean.Flag;
import com.fongmi.android.tv.bean.History;
import com.fongmi.android.tv.bean.Keep;
import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.bean.Value;
import com.fongmi.android.tv.bean.Vod;
import com.fongmi.android.tv.db.AppDatabase;
import com.fongmi.vodplus.module.catalog.CatalogHost;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 第一百零二刀：CatalogHost 只读实现。
 * 站源只给 key/name（不带 api/ext/jar 等配置原文），详情只给线路名与集名
 * （不带播放地址）；写操作（删历史/收藏增删）与直播目录未接入，
 * 一律抛 UnsupportedOperationException 说明，不假装成功。
 * 内容查询走宿主 SiteApi，html/WebHome 站在 SiteApi 里抛的错原样上抛，
 * 模块应在 PageHost.request 的工作线程里调用耗时方法。
 * JSON 形状对齐 SDK fixtures：卡片在 list，分类在 types，
 * 筛选项在 filters[].values[]，页数 pageCount（0 表示未知），
 * 详情 lines[].episodes 是集名字符串数组。
 */
final class ModuleCatalog implements CatalogHost {

    @Override
    public String currentSite() {
        return VodConfig.get().getHome().getKey();
    }

    @Override
    public JSONArray sites() throws Exception {
        JSONArray array = new JSONArray();
        for (Site site : VodConfig.get().getSites()) {
            if (site == null || site.isHide() || site.getKey().isEmpty()) continue;
            JSONObject item = new JSONObject();
            // SDK fixtures 里站源标识叫 id，宿主站表叫 key，两个都给且同值。
            item.put("id", site.getKey());
            item.put("key", site.getKey());
            item.put("name", nz(site.getDisplayName(), site.getName()));
            array.put(item);
        }
        return array;
    }

    @Override
    public JSONObject home(String site) throws Exception {
        Site target = resolveSite(site);
        return catalog(target.getKey(), SiteApi.homeContent(target));
    }

    @Override
    public JSONObject category(String site, String typeId, int page, Map<String, String> filters) throws Exception {
        Site target = resolveSite(site);
        HashMap<String, String> extend = new HashMap<>();
        if (filters != null)
            for (Map.Entry<String, String> entry : filters.entrySet())
                if (entry.getKey() != null && entry.getValue() != null)
                    extend.put(entry.getKey(), entry.getValue());
        Result result = SiteApi.categoryContent(target.getKey(), nz(typeId),
                String.valueOf(Math.max(1, page)), true, extend);
        return catalog(target.getKey(), result);
    }

    @Override
    public JSONObject search(String site, String keyword, int page) throws Exception {
        if (keyword == null || keyword.trim().isEmpty())
            throw new IllegalArgumentException("搜索关键词不能为空");
        Site target = resolveSite(site);
        Result result = SiteApi.searchContent(target, keyword.trim(), false,
                String.valueOf(Math.max(1, page)));
        return catalog(target.getKey(), result);
    }

    @Override
    public JSONObject detail(String site, String mediaId) throws Exception {
        Site target = resolveSite(site);
        String id = requireId(mediaId);
        Result result = SiteApi.detailContent(target.getKey(), id);
        if (result == null || result.getList().isEmpty())
            throw new IllegalStateException(result != null && result.hasMsg()
                    ? result.getMsg() : "未获取到详情");
        Vod vod = result.getVod();
        JSONObject item = card(target.getKey(), vod);
        if (item.optString("id").isEmpty()) item.put("id", id);
        item.put("area", vod.getArea());
        item.put("director", vod.getDirector());
        item.put("actors", vod.getActor());
        item.put("description", vod.getContent());
        item.put("doubanId", "");
        if (vod.getFlags().isEmpty()) vod.setFlags();
        JSONArray lines = new JSONArray();
        for (Flag flag : vod.getFlags()) {
            if (flag == null) continue;
            JSONObject line = new JSONObject();
            line.put("name", nz(flag.getShow(), flag.getFlag()));
            JSONArray episodes = new JSONArray();
            for (Episode episode : flag.getEpisodes())
                if (episode != null) episodes.put(nz(episode.getName(), episode.getDisplayName()));
            line.put("episodes", episodes);
            lines.put(line);
        }
        item.put("lines", lines);
        return item;
    }

    /**
     * 宿主没有原生推荐接口：详情结果里除本体外的条目（部分源会带相关推荐）
     * 作为推荐返回，没有就给空列表；第 2 页起直接空，不重复请求。
     */
    @Override
    public JSONObject recommend(String site, String mediaId, int page) throws Exception {
        Site target = resolveSite(site);
        String id = requireId(mediaId);
        JSONArray list = new JSONArray();
        if (page <= 1) {
            Result result = SiteApi.detailContent(target.getKey(), id);
            List<Vod> items = result == null ? java.util.Collections.emptyList() : result.getList();
            for (int i = 1; i < items.size(); i++) {
                Vod vod = items.get(i);
                if (vod == null || id.equals(vod.getId())) continue;
                list.put(card(target.getKey(), vod));
            }
        }
        JSONObject item = new JSONObject();
        item.put("site", target.getKey());
        item.put("list", list);
        item.put("types", new JSONArray());
        item.put("pageCount", list.length() == 0 ? 0 : 1);
        return item;
    }

    @Override
    public JSONArray history(int limit) throws Exception {
        int max = clampLimit(limit);
        JSONArray array = new JSONArray();
        for (History item : AppDatabase.get().getHistoryDao().find(VodConfig.getCid())) {
            if (item == null || array.length() >= max) continue;
            String[] parts = splitKey(item.getKey());
            JSONObject card = new JSONObject();
            card.put("site", parts[0]);
            card.put("id", parts[1]);
            card.put("title", nz(item.getVodName()));
            card.put("poster", nz(item.getVodPic()));
            card.put("year", item.getYear());
            card.put("type", item.getTypeName());
            card.put("remarks", item.getVodRemarks());
            card.put("key", nz(item.getKey()));
            card.put("position", Math.max(0, item.getPosition()));
            card.put("duration", Math.max(0, item.getDuration()));
            array.put(card);
        }
        return array;
    }

    @Override
    public JSONArray favorites(int limit) throws Exception {
        int max = clampLimit(limit);
        int cid = VodConfig.getCid();
        JSONArray array = new JSONArray();
        for (Keep item : AppDatabase.get().getKeepDao().getVod()) {
            // getVod() 不分配置，只给当前配置的收藏。
            if (item == null || item.getCid() != cid || array.length() >= max) continue;
            String[] parts = splitKey(item.getKey());
            JSONObject card = new JSONObject();
            card.put("site", parts[0]);
            card.put("id", parts[1]);
            card.put("title", nz(item.getVodName()));
            card.put("poster", nz(item.getVodPic()));
            card.put("key", nz(item.getKey()));
            array.put(card);
        }
        return array;
    }

    @Override
    public boolean isFavorite(String site, String mediaId) throws Exception {
        if (site == null || site.trim().isEmpty() || mediaId == null || mediaId.trim().isEmpty())
            return false;
        String key = site.trim() + AppDatabase.SYMBOL + mediaId.trim();
        return AppDatabase.get().getKeepDao().find(VodConfig.getCid(), key) != null;
    }

    @Override
    public void removeHistory(String key) throws Exception {
        throw new UnsupportedOperationException("当前宿主 catalog 只读，不支持删除历史记录");
    }

    @Override
    public void addFavorite(String site, String mediaId, String title, String poster) throws Exception {
        throw new UnsupportedOperationException("当前宿主 catalog 只读，不支持添加收藏");
    }

    @Override
    public void deleteFavorite(String site, String mediaId) throws Exception {
        throw new UnsupportedOperationException("当前宿主 catalog 只读，不支持删除收藏");
    }

    @Override
    public void removeFavorite(String key) throws Exception {
        throw new UnsupportedOperationException("当前宿主 catalog 只读，不支持删除收藏");
    }

    @Override
    public JSONArray liveGroups() throws Exception {
        throw new UnsupportedOperationException("当前宿主未接入直播目录，不支持 liveGroups");
    }

    @Override
    public JSONArray programs(String group, String channel) throws Exception {
        throw new UnsupportedOperationException("当前宿主未接入直播目录，不支持 programs");
    }

    @Override
    public JSONArray liveLines() throws Exception {
        throw new UnsupportedOperationException("当前宿主未接入直播目录，不支持 liveLines");
    }

    /** site 为空取当前站；当前站可能是本地临时站，不在站表里也要能解析。 */
    private static Site resolveSite(String site) {
        String key = site == null ? "" : site.trim();
        Site home = VodConfig.get().getHome();
        if (key.isEmpty()) {
            if (!home.isEmpty()) return home;
            throw new IllegalArgumentException("当前没有选中的站源");
        }
        if (key.equals(home.getKey())) return home;
        Site found = VodConfig.get().getSite(key);
        if (found == null || found.isEmpty())
            throw new IllegalArgumentException("站源不存在：" + key);
        return found;
    }

    private static String requireId(String mediaId) {
        if (mediaId == null || mediaId.trim().isEmpty())
            throw new IllegalArgumentException("媒体 ID 不能为空");
        return mediaId.trim();
    }

    private static int clampLimit(int limit) {
        return Math.max(1, Math.min(200, limit));
    }

    /**
     * 历史/收藏 key 形如 siteKey@@@vodId（历史个别路径带第三段 cid），
     * 与宿主 History/Keep.getVodId() 同口径只取第二段；拆不开不抛错。
     */
    private static String[] splitKey(String key) {
        String[] parts = nz(key).split(AppDatabase.SYMBOL);
        return new String[]{parts.length > 0 ? parts[0] : "",
                parts.length > 1 ? parts[1] : ""};
    }

    private static JSONObject catalog(String siteKey, Result result) throws Exception {
        JSONArray list = new JSONArray();
        JSONArray types = new JSONArray();
        int pageCount = 0;
        if (result != null) {
            pageCount = result.getPageCount();
            for (Vod vod : result.getList())
                if (vod != null) list.put(card(siteKey, vod));
            for (Class type : result.getTypes()) {
                if (type == null) continue;
                JSONObject item = new JSONObject();
                item.put("id", type.getTypeId());
                item.put("name", type.getTypeName());
                List<Filter> filters = type.getFilters();
                if (filters.isEmpty()) {
                    List<Filter> mapped = result.getFilters().get(type.getTypeId());
                    if (mapped != null) filters = mapped;
                }
                item.put("filters", filters(filters));
                types.put(item);
            }
        }
        JSONObject item = new JSONObject();
        item.put("site", siteKey);
        item.put("list", list);
        item.put("types", types);
        item.put("pageCount", pageCount);
        return item;
    }

    private static JSONArray filters(List<Filter> filters) throws Exception {
        JSONArray array = new JSONArray();
        for (Filter filter : filters) {
            if (filter == null) continue;
            JSONObject item = new JSONObject();
            item.put("key", nz(filter.getKey()));
            item.put("name", filter.getName());
            item.put("init", nz(filter.getInit()));
            JSONArray values = new JSONArray();
            for (Value value : filter.getValue()) {
                if (value == null) continue;
                JSONObject option = new JSONObject();
                option.put("name", value.getN());
                option.put("value", value.getV());
                values.put(option);
            }
            item.put("values", values);
            array.put(item);
        }
        return array;
    }

    private static JSONObject card(String siteKey, Vod vod) throws Exception {
        JSONObject item = new JSONObject();
        item.put("site", nz(vod.getSiteKey(), siteKey));
        item.put("id", vod.getId());
        item.put("title", vod.getName());
        item.put("poster", vod.getPic());
        item.put("year", vod.getYear());
        item.put("type", vod.getTypeName());
        item.put("remarks", vod.getRemarks());
        item.put("folder", vod.isFolder());
        item.put("action", vod.isAction());
        return item;
    }

    private static String nz(String value) {
        return value == null ? "" : value;
    }

    private static String nz(String value, String fallback) {
        return value == null || value.isEmpty() ? nz(fallback) : value;
    }
}
