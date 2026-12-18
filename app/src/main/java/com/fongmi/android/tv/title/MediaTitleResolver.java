package com.fongmi.android.tv.title;

import com.fongmi.android.tv.bean.TmdbConfig;
import com.fongmi.android.tv.bean.TmdbItem;
import com.fongmi.android.tv.utils.TmdbLanguagePolicy;
import com.fongmi.android.tv.setting.Setting;
import com.github.catvod.crawler.SpiderDebug;

import java.util.ArrayList;
import java.util.List;

public final class MediaTitleResolver {

    private final MediaTitleParser parser;

    public MediaTitleResolver() {
        this(new MediaTitleParser());
    }

    MediaTitleResolver(MediaTitleParser parser) {
        this.parser = parser;
    }

    public MediaTitleResolution resolve(MediaTitleRequest request) {
        MediaTitleRequest safe = enrichLearning(request);
        MediaTitleResolution resolution = parser.parse(safe);
        applyTmdbCache(safe, resolution);
        SpiderDebug.log("title", "rule source=%s ruleSource=%s raw=%s canonical=%s confidence=%.2f context=%.2f/%d breakdown=%s degradation=%s candidates=%s",
                resolution.getSource(), resolution.getRuleSource(), safe.getRawTitle(), resolution.getCanonicalTitle(), resolution.getConfidence(),
                resolution.getContextConfidence(), resolution.getContextGroupSize(), resolution.getConfidenceBreakdown(), resolution.getDegradationReason(), resolution.queryTitles());
        return resolution;
    }

    public List<String> queryTitles(MediaTitleRequest request, int limit) {
        return queryTitles(resolve(request), limit);
    }


    public List<String> queryCleanedTitles(MediaTitleRequest request, int limit) {
        List<String> result = new ArrayList<>();
        for (String title : parser.cleanSearchTitles(request)) {
            if (title.isEmpty()) continue;
            boolean exists = false;
            for (String item : result) if (item.equalsIgnoreCase(title)) { exists = true; break; }
            if (!exists) result.add(title);
            if (result.size() >= limit) break;
        }
        return result;
    }

    private List<String> queryTitles(MediaTitleResolution resolution, int limit) {
        List<String> result = new ArrayList<>();
        for (String title : resolution.queryTitles()) {
            if (title.isEmpty()) continue;
            boolean exists = false;
            for (String item : result) if (item.equalsIgnoreCase(title)) { exists = true; break; }
            if (!exists) result.add(title);
            if (result.size() >= limit) break;
        }
        return result;
    }

    private MediaTitleRequest enrichLearning(MediaTitleRequest request) {
        MediaTitleRequest safe = request == null ? MediaTitleRequest.builder().build() : request;
        List<MediaTitleLearningExample> examples = new ArrayList<>(safe.getLearningExamples());
        examples.addAll(MediaTitleLearningStore.load().find(safe, 5));
        examples.addAll(Setting.getDanmakuMatchCache().learningExamples(parser.cleanTitle(safe.getRawTitle())));
        List<String> contextTitles = new ArrayList<>(safe.getContextTitles());
        addContextTitle(contextTitles, safe.getSearchKeyword(), safe.getRawTitle());
        return MediaTitleRequest.builder()
                .siteKey(safe.getSiteKey())
                .vodId(safe.getVodId())
                .rawTitle(safe.getRawTitle())
                .rawRemarks(safe.getRawRemarks())
                .searchKeyword(safe.getSearchKeyword())
                .vodYear(safe.getVodYear())
                .episodeName(safe.getEpisodeName())
                .flag(safe.getFlag())
                .source(safe.getSource())
                .folderName(safe.getFolderName())
                .contextTitles(contextTitles)
                .tmdbId(safe.getTmdbId())
                .tmdbSeasonNumber(safe.getTmdbSeasonNumber())
                .learningExamples(examples)
                .build();
    }

    private void addContextTitle(List<String> values, String candidate, String rawTitle) {
        if (candidate == null || candidate.trim().isEmpty() || candidate.equalsIgnoreCase(rawTitle)) return;
        for (String value : values) if (value.equalsIgnoreCase(candidate)) return;
        values.add(candidate);
    }

    private void applyTmdbCache(MediaTitleRequest request, MediaTitleResolution resolution) {
        TmdbItem item = Setting.getTmdbMatchCache().find(request.getSiteKey(), request.getVodId(), request.getRawTitle(), TmdbLanguagePolicy.requestLanguage(TmdbConfig.effectiveCurrent(), Setting.getLanguage()));
        if (item == null || item.getTitle().isEmpty()) return;
        if (!isTmdbCacheCompatible(item, resolution)) return;
        resolution.setCanonicalTitle(item.getTitle());
        resolution.setMediaType(item.getMediaType());
        resolution.setConfidence(0.95f);
        resolution.setSource(MediaTitleResolution.SOURCE_TMDB_CACHE);
        resolution.setDegradationReason("");
        resolution.setConfidenceBreakdown(resolution.getConfidenceBreakdown() + ",tmdb=1.00,final=0.95");
        resolution.addCandidate(MediaTitleCandidate.of(item.getTitle(), MediaTitleCandidate.SOURCE_TMDB, 0.96f));
    }

    private boolean isTmdbCacheCompatible(TmdbItem item, MediaTitleResolution resolution) {
        String cached = parser.normalizeSearchText(item.getTitle());
        String parsed = parser.normalizeSearchText(resolution.getCanonicalTitle());
        boolean compatible = parsed.isEmpty() || cached.equals(parsed);
        if (!compatible) SpiderDebug.log("title", "skip tmdb-cache raw=%s cached=%s parsed=%s", resolution.getRawTitle(), item.getTitle(), resolution.getCanonicalTitle());
        return compatible;
    }




}
