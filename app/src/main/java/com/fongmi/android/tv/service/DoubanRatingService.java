package com.fongmi.android.tv.service;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.fongmi.android.tv.bean.TmdbItem;
import com.github.catvod.crawler.SpiderDebug;
import com.github.catvod.utils.Path;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import okhttp3.HttpUrl;
import okhttp3.Request;
import okhttp3.Response;

public class DoubanRatingService {

    private static final int MAX_DOUBAN_RATING_CACHE = 256;
    private static final long DAY = TimeUnit.DAYS.toMillis(1);
    private static final long DOUBAN_CACHE_TTL = DAY * 7;
    private static final long DOUBAN_REQUEST_COOLDOWN = TimeUnit.MINUTES.toMillis(30);
    private static final long DOUBAN_REQUEST_MIN_INTERVAL = 750L;
    private static final String DOUBAN_SUGGEST_URL = "https://movie.douban.com/j/subject_suggest";
    private static final String DOUBAN_SEARCH_PAGE_URL = "https://search.douban.com/movie/subject_search";
    private static final String DOUBAN_ABSTRACT_URL = "https://movie.douban.com/j/subject_abstract";
    private static final String DOUBAN_REFERER = "https://movie.douban.com/";
    private static final String DOUBAN_SEARCH_PAGE_REFERER = "https://search.douban.com/movie/";
    private static final String DOUBAN_MOBILE_REFERER = "https://m.douban.com/movie/subject/%s/";
    private static final String DOUBAN_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36";
    private static final Pattern YEAR = Pattern.compile("(19\\d{2}|20\\d{2})");



    private static final DoubanRatingMemoryCache DOUBAN_RATING_CACHE =
            new DoubanRatingMemoryCache(MAX_DOUBAN_RATING_CACHE, DOUBAN_CACHE_TTL);
    private static final Object DOUBAN_REQUEST_LOCK = new Object();
    private static volatile long doubanRequestBlockedUntil;
    private static volatile long doubanLastRequestAt;
    private static volatile boolean doubanCooldownLoaded;









    public DoubanRating loadDoubanRating(@Nullable String title, @Nullable String mediaType, int year) {
        if (isBlank(title)) return DoubanRating.empty();
        String cacheKey = doubanRatingCacheKey(title, mediaType, year);
        DoubanRating cached = DOUBAN_RATING_CACHE.get(cacheKey, System.currentTimeMillis());
        if (cached != null) return cached;

        List<DoubanSubject> subjects = fetchDoubanSuggest(title, false);
        DoubanRating rating = bestDoubanRating(title, mediaType, year, subjects);
        if (!rating.isEmpty()) return cacheDoubanRating(cacheKey, rating);
        for (DoubanSubject subject : rankDoubanSubjects(title, mediaType, year, subjects, false)) {
            rating = fetchDoubanAbstractRating(subject);
            if (!rating.isEmpty()) return cacheDoubanRating(cacheKey, rating);
        }
        return DoubanRating.empty();
    }

    private static DoubanRating cacheDoubanRating(String cacheKey, DoubanRating rating) {
        DOUBAN_RATING_CACHE.put(cacheKey, rating, System.currentTimeMillis());
        return rating;
    }

    private static String doubanRatingCacheKey(String title, @Nullable String mediaType, int year) {
        String type = isBlank(mediaType) ? "" : DoubanSubject.mediaType(mediaType);
        return type + "|" + normalizeTitle(title) + "|" + year;
    }


    static DoubanRating bestDoubanRating(@Nullable String title, @Nullable String mediaType, int year, @Nullable List<DoubanSubject> subjects) {
        List<DoubanSubject> ranked = rankDoubanSubjects(title, mediaType, year, subjects, true);
        return ranked.isEmpty() ? DoubanRating.empty() : DoubanRating.from(ranked.get(0));
    }


    static List<DoubanSubject> rankDoubanSubjects(@Nullable String title, @Nullable String mediaType, int year, @Nullable List<DoubanSubject> subjects, boolean requireRating) {
        List<DoubanSubject> ranked = new ArrayList<>();
        if (isBlank(title) || subjects == null || subjects.isEmpty()) return ranked;
        String normalizedTitle = normalizeTitle(title);
        String targetType = isBlank(mediaType) ? "" : DoubanSubject.mediaType(mediaType);
        List<DoubanSubjectScore> scored = new ArrayList<>();
        int order = 0;
        for (DoubanSubject subject : subjects) {
            if (subject == null || isBlank(subject.title) || (requireRating && subject.rating <= 0)) {
                order++;
                continue;
            }
            String normalizedSubject = normalizeTitle(subject.title);
            int score = -order;
            if (normalizedSubject.equals(normalizedTitle)) score += 100;
            else if (normalizedSubject.contains(normalizedTitle) || normalizedTitle.contains(normalizedSubject)) score += 40;
            if (!isBlank(targetType) && targetType.equals(subject.mediaType)) score += 20;
            if (year > 0 && subject.year == year) score += 20;
            scored.add(new DoubanSubjectScore(subject, score, order));
            order++;
        }
        scored.sort(Comparator
                .comparingInt((DoubanSubjectScore item) -> item.score).reversed()
                .thenComparingInt(item -> item.order));
        for (DoubanSubjectScore item : scored) ranked.add(item.subject);
        return ranked;
    }































































    private List<DoubanSubject> fetchDoubanSuggest(String keyword) {
        return fetchDoubanSuggest(keyword, true);
    }

    private List<DoubanSubject> fetchDoubanSuggest(String keyword, boolean allowSearchPageFallback) {
        if (isBlank(keyword)) return new ArrayList<>();

        HttpUrl suggestBase = HttpUrl.parse(DOUBAN_SUGGEST_URL);
        if (suggestBase != null) {
            HttpUrl suggestUrl = suggestBase.newBuilder().addQueryParameter("q", keyword).build();
            List<DoubanSubject> subjects = parseDoubanSubjects(
                    requestDouban(suggestUrl, DOUBAN_REFERER, "suggest"));
            if (!subjects.isEmpty()) return subjects;
        }
        if (!allowSearchPageFallback) return new ArrayList<>();

        HttpUrl pageBase = HttpUrl.parse(DOUBAN_SEARCH_PAGE_URL);
        if (pageBase == null) return new ArrayList<>();
        HttpUrl pageUrl = pageBase.newBuilder()
                .addQueryParameter("search_text", keyword)
                .addQueryParameter("cat", "1002")
                .build();
        return parseDoubanSearchPage(
                requestDouban(pageUrl, DOUBAN_SEARCH_PAGE_REFERER, "search_page"));
    }

    private DoubanRating fetchDoubanAbstractRating(DoubanSubject subject) {
        if (subject == null || isBlank(subject.id)) return DoubanRating.empty();
        DoubanRating rating = fetchDoubanAbstractRating(subject.id);
        if (!rating.isEmpty()) return rating;
        return DoubanRating.from(subject);
    }

    private DoubanRating fetchDoubanAbstractRating(String subjectId) {
        if (isBlank(subjectId)) return DoubanRating.empty();
        HttpUrl base = HttpUrl.parse(DOUBAN_ABSTRACT_URL);
        if (base == null) return DoubanRating.empty();
        HttpUrl url = base.newBuilder().addQueryParameter("subject_id", subjectId).build();
        String body = requestDouban(url, DOUBAN_REFERER, "abstract");
        return parseDoubanSubjectAbstract(body);
    }



    static <T> T serializeDoubanRequest(Supplier<T> request) {
        synchronized (DOUBAN_REQUEST_LOCK) {
            return request.get();
        }
    }

    private String requestDouban(HttpUrl url, String referer, String cacheType) {
        if (url == null) return "";
        File file = doubanCacheFile(cacheType, url.toString());
        String cached = readUsableDoubanCache(file, DOUBAN_CACHE_TTL, cacheType);
        if (!isBlank(cached)) return cached;
        if (isDoubanRequestBlocked()) return staleDoubanCache(file, cacheType);

        return serializeDoubanRequest(() -> {
            String refreshedCache = readUsableDoubanCache(file, DOUBAN_CACHE_TTL, cacheType);
            if (!isBlank(refreshedCache)) return refreshedCache;
            if (isDoubanRequestBlocked()) return staleDoubanCache(file, cacheType);
            if (!awaitDoubanRequestSlot()) return staleDoubanCache(file, cacheType);

            Request request = new Request.Builder()
                    .url(url)
                    .header("User-Agent", DOUBAN_UA)
                    .header("Referer", isBlank(referer) ? DOUBAN_REFERER : referer)
                    .header("Accept", "text/html,application/json,text/plain;q=0.9,*/*;q=0.8")
                    .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
                    .build();
            try (Response response = com.github.catvod.net.OkHttp.client().newCall(request).execute()) {
                if (!response.isSuccessful() || response.body() == null) {
                    if (shouldCoolDownDoubanRequests(cacheType, response.code())) blockDoubanRequests();
                    SpiderDebug.log("personal-rec", "Douban request rejected url=%s status=%d", url, response.code());
                    return staleDoubanCache(file, cacheType);
                }
                String body = response.body().string();
                if ("search_page".equals(cacheType) && hasDoubanSearchPageError(body)) {
                    blockDoubanRequests();
                    SpiderDebug.log("personal-rec", "Douban requests cooling down after search rejection url=%s", url);
                    return staleDoubanCache(file, cacheType);
                }
                if (!isCacheableDoubanResponse(body)) {
                    SpiderDebug.log("personal-rec", "Douban response ignored url=%s", url);
                    return staleDoubanCache(file, cacheType);
                }
                writeDoubanCache(file, body);
                return body;
            } catch (Throwable e) {
                SpiderDebug.log("personal-rec", "Douban request failed url=%s error=%s", url, e.getMessage());
                return staleDoubanCache(file, cacheType);
            }
        });
    }

    static boolean shouldCoolDownDoubanRequests(String cacheType, int status) {
        if (status == 418 || status == 429) return true;
        if (status != 403) return false;
        return "suggest".equals(cacheType)
                || "search_page".equals(cacheType)
                || "abstract".equals(cacheType);
    }

    static long doubanRequestDelay(long now, long lastRequestAt, long minInterval) {
        if (lastRequestAt <= 0 || minInterval <= 0) return 0L;
        return Math.max(0L, lastRequestAt + minInterval - now);
    }

    private static boolean awaitDoubanRequestSlot() {
        long delay = doubanRequestDelay(System.currentTimeMillis(), doubanLastRequestAt, DOUBAN_REQUEST_MIN_INTERVAL);
        try {
            if (delay > 0) Thread.sleep(delay);
            doubanLastRequestAt = System.currentTimeMillis();
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private String staleDoubanCache(File file, String cacheType) {
        String stale = readUsableDoubanCache(file, Long.MAX_VALUE, cacheType);
        return stale == null ? "" : stale;
    }

    private String readUsableDoubanCache(File file, long ttl, String cacheType) {
        String body = readDoubanCache(file, ttl);
        if (isBlank(body)) return null;
        return isCacheableDoubanResponse(body) ? body : null;
    }

    private boolean isDoubanRequestBlocked() {
        if (!doubanCooldownLoaded) {
            synchronized (DOUBAN_REQUEST_LOCK) {
                if (!doubanCooldownLoaded) {
                    doubanRequestBlockedUntil = readDoubanCooldown();
                    doubanCooldownLoaded = true;
                }
            }
        }
        return System.currentTimeMillis() < doubanRequestBlockedUntil;
    }

    private void blockDoubanRequests() {
        long blockedUntil = System.currentTimeMillis() + DOUBAN_REQUEST_COOLDOWN;
        doubanRequestBlockedUntil = Math.max(doubanRequestBlockedUntil, blockedUntil);
        doubanCooldownLoaded = true;
        persistDoubanCooldown(doubanRequestBlockedUntil);
    }

    static List<DoubanSubject> parseDoubanSearchPage(String body) {
        return parseDoubanSubjects(extractAssignedJsonObject(body, "window.__DATA__"));
    }

    private static String extractAssignedJsonObject(String body, String marker) {
        if (isBlank(body) || isBlank(marker)) return "";
        int markerIndex = body.indexOf(marker);
        if (markerIndex < 0) return "";
        int start = body.indexOf('{', markerIndex + marker.length());
        if (start < 0) return "";

        int depth = 0;
        boolean inString = false;
        boolean escaped = false;
        for (int index = start; index < body.length(); index++) {
            char value = body.charAt(index);
            if (inString) {
                if (escaped) {
                    escaped = false;
                } else if (value == '\\') {
                    escaped = true;
                } else if (value == '"') {
                    inString = false;
                }
                continue;
            }
            if (value == '"') {
                inString = true;
            } else if (value == '{') {
                depth++;
            } else if (value == '}' && --depth == 0) {
                return body.substring(start, index + 1);
            }
        }
        return "";
    }
    static List<DoubanSubject> parseDoubanSubjects(String body) {
        List<DoubanSubject> subjects = new ArrayList<>();
        if (isBlank(body)) return subjects;
        try {
            JsonElement element = JsonParser.parseString(body);
            Set<String> seen = new HashSet<>();
            if (element == null) return subjects;
            if (element.isJsonArray()) {
                appendDoubanSearchSubjects(element.getAsJsonArray(), subjects, seen);
                return subjects;
            }
            if (!element.isJsonObject()) return subjects;

            JsonObject root = element.getAsJsonObject();
            appendDoubanSearchSubjects(jsonArray(root, "smart_box"), subjects, seen);
            JsonElement subjectElement = root.get("subjects");
            if (subjectElement != null && subjectElement.isJsonArray()) {
                appendDoubanSearchSubjects(subjectElement.getAsJsonArray(), subjects, seen);
            } else if (subjectElement != null && subjectElement.isJsonObject()) {
                appendDoubanSearchSubjects(jsonArray(subjectElement.getAsJsonObject(), "items"), subjects, seen);
            }
            appendDoubanSearchSubjects(jsonArray(root, "items"), subjects, seen);
        } catch (Throwable ignored) {
            return new ArrayList<>();
        }
        return subjects;
    }

    private static void appendDoubanSearchSubjects(@Nullable JsonArray items, List<DoubanSubject> subjects, Set<String> seen) {
        if (items == null) return;
        for (JsonElement item : items) {
            if (item == null || !item.isJsonObject()) continue;
            DoubanSubject subject = DoubanSubject.fromSearchItem(item.getAsJsonObject());
            if (subject == null) continue;
            String key = !isBlank(subject.id)
                    ? "id:" + subject.id
                    : subject.mediaType + "|" + normalizeTitle(subject.title) + "|" + subject.year;
            if (seen.add(key)) subjects.add(subject);
        }
    }

    @Nullable
    private static JsonArray jsonArray(JsonObject object, String key) {
        if (object == null || !object.has(key) || object.get(key).isJsonNull() || !object.get(key).isJsonArray()) return null;
        return object.getAsJsonArray(key);
    }

    static DoubanRating parseDoubanSubjectAbstract(String body) {
        if (isBlank(body)) return DoubanRating.empty();
        try {
            JsonElement element = JsonParser.parseString(body);
            if (element == null || !element.isJsonObject()) return DoubanRating.empty();
            JsonObject root = element.getAsJsonObject();
            JsonObject subject = root.has("subject") && root.get("subject").isJsonObject()
                    ? root.getAsJsonObject("subject")
                    : root;
            DoubanSubject parsed = DoubanSubject.from(subject);
            return DoubanRating.from(parsed);
        } catch (Throwable ignored) {
            return DoubanRating.empty();
        }
    }


    private File doubanCacheFile(String type, String key) {
        File dir = doubanCacheDirectory();
        return dir == null ? null : new File(dir, type + "_" + md5(key) + ".json");
    }

    private File doubanCooldownFile() {
        File dir = doubanCacheDirectory();
        return dir == null ? null : new File(dir, "request_cooldown.txt");
    }

    @Nullable
    private File doubanCacheDirectory() {
        try {
            File dir = new File(Path.cache(), "douban_rec");
            if (!dir.exists() && !dir.mkdirs()) return null;
            return dir;
        } catch (Throwable e) {
            return null;
        }
    }

    private long readDoubanCooldown() {
        String value = readDoubanCache(doubanCooldownFile(), Long.MAX_VALUE);
        if (isBlank(value)) return 0L;
        try {
            return Long.parseLong(value.trim());
        } catch (Throwable ignored) {
            return 0L;
        }
    }

    private void persistDoubanCooldown(long blockedUntil) {
        writeDoubanCache(doubanCooldownFile(), String.valueOf(blockedUntil));
    }

    private String readDoubanCache(File file, long ttl) {
        try {
            if (file == null || !file.exists() || file.length() <= 0) return null;
            if (ttl != Long.MAX_VALUE && System.currentTimeMillis() - file.lastModified() > ttl) return null;
            return Path.read(file);
        } catch (Throwable e) {
            return null;
        }
    }

    private void writeDoubanCache(File file, String body) {
        try {
            if (file == null || isBlank(body)) return;
            Path.write(file, body.getBytes(StandardCharsets.UTF_8));
        } catch (Throwable ignored) {
        }
    }

    static boolean isCacheableDoubanResponse(String body) {
        if (isBlank(body)) return false;
        try {
            JsonElement element = JsonParser.parseString(body);
            if (element != null && element.isJsonArray()) return true;
            if (element != null && element.isJsonObject()) {
                return !hasDoubanApiError(element.getAsJsonObject());
            }
        } catch (Throwable ignored) {
        }
        JsonObject data = doubanSearchPageData(body);
        return data != null && !hasDoubanSearchPageError(data);
    }

    private static boolean hasDoubanApiError(JsonObject object) {
        if (object == null || hasDoubanSearchPageError(object)) return true;
        if (object.has("code") && !object.get("code").isJsonNull()) {
            try {
                if (object.get("code").getAsInt() != 0) return true;
            } catch (Throwable ignored) {
                try {
                    String code = object.get("code").getAsString();
                    if (!isBlank(code) && !"0".equals(code.trim())) return true;
                } catch (Throwable ignoredAgain) {
                    return true;
                }
            }
        }
        if (!object.has("msg") || object.get("msg").isJsonNull()) return false;
        try {
            String message = object.get("msg").getAsString();
            String normalized = Objects.toString(message, "").trim().toLowerCase(Locale.ROOT);
            return normalized.contains("login")
                    || normalized.contains("forbidden")
                    || normalized.contains("访问太频繁")
                    || normalized.contains("请求太频繁");
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean hasDoubanSearchPageError(String body) {
        JsonObject data = doubanSearchPageData(body);
        return data != null && hasDoubanSearchPageError(data);
    }

    private static boolean hasDoubanSearchPageError(JsonObject data) {
        if (data == null || !data.has("error_info") || data.get("error_info").isJsonNull() || !data.get("error_info").isJsonPrimitive()) return false;
        try {
            return !isBlank(data.get("error_info").getAsString());
        } catch (Throwable ignored) {
            return false;
        }
    }

    @Nullable
    private static JsonObject doubanSearchPageData(String body) {
        String json = extractAssignedJsonObject(body, "window.__DATA__");
        if (isBlank(json)) return null;
        try {
            JsonElement element = JsonParser.parseString(json);
            return element != null && element.isJsonObject() ? element.getAsJsonObject() : null;
        } catch (Throwable ignored) {
            return null;
        }
    }







    private String md5(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("MD5");
            byte[] bytes = digest.digest(Objects.toString(text, "").getBytes(StandardCharsets.UTF_8));
            StringBuilder builder = new StringBuilder();
            for (byte value : bytes) builder.append(String.format(Locale.US, "%02x", value));
            return builder.toString();
        } catch (Throwable e) {
            return Integer.toHexString(Objects.toString(text, "").hashCode());
        }
    }








    static String normalizeTitle(String text) {
        return Objects.toString(text, "").replaceAll("[\\s·•・._\\-/\\\\|()（）\\[\\]【】《》<>:：,，.。]+", "").trim().toLowerCase(Locale.ROOT);
    }

    private static boolean isBlank(String text) {
        return text == null || text.trim().isEmpty();
    }





    private static final class DoubanSubjectScore {

        private final DoubanSubject subject;
        private final int score;
        private final int order;

        private DoubanSubjectScore(DoubanSubject subject, int score, int order) {
            this.subject = subject;
            this.score = score;
            this.order = order;
        }
    }





    private static final class TmdbSeedData {

        private final TmdbItem seedItem;
        private final List<TmdbItem> recommendations;
        private final List<TmdbItem> similar;
        private final long time;

        private TmdbSeedData(TmdbItem seedItem, List<TmdbItem> recommendations, List<TmdbItem> similar, long time) {
            this.seedItem = seedItem;
            this.recommendations = recommendations == null ? new ArrayList<>() : new ArrayList<>(recommendations);
            this.similar = similar == null ? new ArrayList<>() : new ArrayList<>(similar);
            this.time = time;
        }
    }







    static final class DoubanRatingMemoryCache {

        private final int maxSize;
        private final long ttlMillis;
        private final LinkedHashMap<String, CacheEntry> values;

        DoubanRatingMemoryCache(int maxSize, long ttlMillis) {
            this.maxSize = Math.max(1, maxSize);
            this.ttlMillis = Math.max(1L, ttlMillis);
            this.values = new LinkedHashMap<>(16, 0.75f, true);
        }

        synchronized DoubanRating get(String key, long now) {
            CacheEntry entry = values.get(key);
            if (entry == null) return null;
            if (now - entry.cachedAt <= ttlMillis) return entry.rating;
            values.remove(key);
            return null;
        }

        synchronized void put(String key, DoubanRating rating, long now) {
            if (isBlank(key) || rating == null || rating.isEmpty()) return;
            values.put(key, new CacheEntry(rating, now));
            while (values.size() > maxSize) values.remove(values.keySet().iterator().next());
        }

        private static final class CacheEntry {

            private final DoubanRating rating;
            private final long cachedAt;

            private CacheEntry(DoubanRating rating, long cachedAt) {
                this.rating = rating;
                this.cachedAt = cachedAt;
            }
        }
    }


    public static final class DoubanRating {

        private static final DoubanRating EMPTY = new DoubanRating("", "", "", 0, 0.0);

        private final String id;
        private final String title;
        private final String mediaType;
        private final int year;
        private final double rating;

        private DoubanRating(String id, String title, String mediaType, int year, double rating) {
            this.id = id == null ? "" : id.trim();
            this.title = title == null ? "" : title.trim();
            this.mediaType = mediaType == null ? "" : mediaType.trim();
            this.year = year;
            this.rating = rating;
        }

        static DoubanRating from(DoubanSubject subject) {
            if (subject == null || subject.rating <= 0) return empty();
            return new DoubanRating(subject.id, subject.title, subject.mediaType, subject.year, subject.rating);
        }

        public static DoubanRating empty() {
            return EMPTY;
        }

        public boolean isEmpty() {
            return rating <= 0 || isBlank(title);
        }

        public String getId() {
            return id;
        }

        public String getTitle() {
            return title;
        }

        public String getMediaType() {
            return mediaType;
        }

        public int getYear() {
            return year;
        }

        public double getRating() {
            return rating;
        }
    }

    static final class DoubanSubject {

        final String id;
        final String title;
        final String mediaType;
        final int year;
        final String posterUrl;
        final double rating;

        private DoubanSubject(String id, String title, String mediaType, int year, String posterUrl, double rating) {
            this.id = nullToEmpty(id);
            this.title = nullToEmpty(title);
            this.mediaType = nullToEmpty(mediaType);
            this.year = year;
            this.posterUrl = nullToEmpty(posterUrl);
            this.rating = rating;
        }

        static DoubanSubject from(@NonNull JsonObject object) {
            String title = string(object, "title", "name");
            if (isBlank(title)) return null;
            String type = mediaType(string(object, "type", "subtype"));
            if ("movie".equals(type) && isTvLike(object)) type = "tv";
            int year = firstYear(string(object, "year", "release_year", "sub_title", "card_subtitle"));
            if (year == 0) year = firstYear(title);
            String poster = highResPoster(poster(object));
            return new DoubanSubject(string(object, "id"), title, type, year, poster, rating(object));
        }

        static DoubanSubject fromSearchItem(@NonNull JsonObject item) {
            String layout = string(item, "layout");
            if (!isBlank(layout) && !"subject".equals(layout)) return null;
            JsonObject target = jsonObject(item, "target");
            if (target == null) return from(item);
            JsonObject subject = target.deepCopy();
            String targetType = string(item, "target_type");
            if (!isBlank(targetType) && isBlank(string(subject, "type", "subtype"))) subject.addProperty("type", targetType);
            return from(subject);
        }

        TmdbItem toTmdbItem() {
            return new TmdbItem(doubanIntId(), mediaType, title, subtitle(), "", posterUrl, "", "", rating, "", "", new ArrayList<>(), "", 0.0, rating);
        }

        private int doubanIntId() {
            if (!isBlank(id)) {
                try {
                    long value = Long.parseLong(id);
                    if (value > 0 && value <= Integer.MAX_VALUE) return (int) -value;
                } catch (NumberFormatException ignored) {
                }
            }
            return -Math.abs((title + year).hashCode());
        }

        private String subtitle() {
            List<String> parts = new ArrayList<>();
            parts.add("tv".equals(mediaType) ? "剧集" : "电影");
            if (year > 0) parts.add(String.valueOf(year));
            if (rating > 0) parts.add(String.format(Locale.US, "评分 %.1f", rating));
            return String.join(" · ", parts);
        }

        private static String mediaType(String value) {
            String type = nullToEmpty(value).toLowerCase(Locale.ROOT);
            if (type.contains("tv") || type.contains("series") || type.contains("电视剧") || type.contains("剧集") || type.contains("劇集") || type.contains("电视")) return "tv";
            return "movie";
        }

        private static boolean isTvLike(JsonObject object) {
            if (bool(object, "is_tv") || number(object, "episode", "episodes_count") > 0) return true;
            JsonArray labels = jsonArray(object, "labels");
            if (labels != null) {
                for (JsonElement element : labels) {
                    String label = element != null && element.isJsonPrimitive()
                            ? element.getAsString()
                            : element != null && element.isJsonObject()
                            ? string(element.getAsJsonObject(), "text", "name", "title")
                            : "";
                    if ("tv".equals(mediaType(label))) return true;
                }
            }
            String moreUrl = string(object, "more_url").toLowerCase(Locale.ROOT);
            return moreUrl.contains("is_tv:'1'")
                    || moreUrl.contains("is_tv%3a%271%27")
                    || moreUrl.contains("is_tv=1");
        }

        private static int firstYear(String text) {
            Matcher matcher = YEAR.matcher(Objects.toString(text, ""));
            return matcher.find() ? Integer.parseInt(matcher.group(1)) : 0;
        }

        private static String highResPoster(String url) {
            String value = nullToEmpty(url);
            if (value.contains("s_ratio_poster")) return value.replace("s_ratio_poster", "m_ratio_poster");
            return value;
        }

        private static String poster(JsonObject object) {
            String poster = string(object, "img", "cover_url", "cover");
            if (!isBlank(poster)) return poster;
            JsonObject pic = jsonObject(object, "pic");
            if (pic != null) return string(pic, "large", "normal", "url");
            return "";
        }

        private static double rating(JsonObject object) {
            double value = number(object, "rating", "rate");
            if (value > 0) return value;
            JsonObject rating = jsonObject(object, "rating");
            return rating == null ? 0.0 : number(rating, "value", "average", "rating");
        }

        private static String string(JsonObject object, String... keys) {
            for (String key : keys) {
                if (object == null || !object.has(key) || object.get(key).isJsonNull() || !object.get(key).isJsonPrimitive()) continue;
                String value = object.get(key).getAsString();
                if (!isBlank(value)) return value.trim();
            }
            return "";
        }

        private static double number(JsonObject object, String... keys) {
            for (String key : keys) {
                if (object == null || !object.has(key) || object.get(key).isJsonNull() || !object.get(key).isJsonPrimitive()) continue;
                try {
                    String value = object.get(key).getAsString();
                    if (!isBlank(value)) return Double.parseDouble(value);
                } catch (Throwable ignored) {
                }
            }
            return 0.0;
        }

        private static boolean bool(JsonObject object, String key) {
            if (object == null || !object.has(key) || object.get(key).isJsonNull() || !object.get(key).isJsonPrimitive()) return false;
            try {
                return object.get(key).getAsBoolean();
            } catch (Throwable ignored) {
                return false;
            }
        }

        private static JsonObject jsonObject(JsonObject object, String key) {
            if (object == null || !object.has(key) || object.get(key).isJsonNull() || !object.get(key).isJsonObject()) return null;
            return object.getAsJsonObject(key);
        }

        private static String nullToEmpty(String value) {
            return value == null ? "" : value.trim();
        }
    }
}
