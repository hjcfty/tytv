package com.fongmi.android.tv.api.loader;

import com.github.catvod.crawler.Spider;
import com.github.catvod.crawler.SpiderNull;

import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

final class SpiderInit {

    private static final ThreadLocal<Map<ConcurrentHashMap<String, Spider>, Set<String>>> INITIALIZING = new ThreadLocal<>();

    @FunctionalInterface
    interface Initializer {
        void init(Spider spider) throws Exception;
    }

    static Spider load(ConcurrentHashMap<String, Spider> spiders, String key,
                       Callable<Spider> factory, Initializer initializer, Consumer<Throwable> log) {
        Map<ConcurrentHashMap<String, Spider>, Set<String>> active = INITIALIZING.get();
        if (active != null && active.getOrDefault(spiders, Set.of()).contains(key)) {
            throw new IllegalStateException("Recursive update");
        }
        if (active == null) {
            active = new IdentityHashMap<>();
            INITIALIZING.set(active);
        }
        active.computeIfAbsent(spiders, ignored -> new HashSet<>()).add(key);
        try {
            return loadInternal(spiders, key, factory, initializer, log);
        } finally {
            Set<String> keys = active.get(spiders);
            if (keys != null) {
                keys.remove(key);
                if (keys.isEmpty()) active.remove(spiders);
            }
            if (active.isEmpty()) INITIALIZING.remove();
        }
    }

    private static Spider loadInternal(ConcurrentHashMap<String, Spider> spiders, String key,
                                       Callable<Spider> factory, Initializer initializer, Consumer<Throwable> log) {
        Spider result = spiders.computeIfAbsent(key, ignored -> create(factory, initializer, log));
        return result != null ? result : new SpiderNull();
    }

    static Spider create(Callable<Spider> factory, Initializer initializer, Consumer<Throwable> log) {
        Spider spider = null;
        try {
            spider = Objects.requireNonNull(factory.call(), "Spider factory returned null");
            initializer.init(spider);
            return spider;
        } catch (Throwable failure) {
            if (spider != null) {
                try {
                    spider.destroy();
                } catch (Throwable cleanup) {
                    suppress(failure, cleanup);
                }
            }
            try {
                log.accept(failure);
            } catch (Throwable diagnostic) {
                suppress(failure, diagnostic);
                printBestEffort(failure);
            }
            return null;
        }
    }

    private static void printBestEffort(Throwable failure) {
        try {
            failure.printStackTrace();
        } catch (Throwable ignored) {
        }
    }
    private static void suppress(Throwable failure, Throwable secondary) {
        if (failure == secondary) return;
        try {
            failure.addSuppressed(secondary);
        } catch (Throwable ignored) {
            printBestEffort(secondary);
        }
    }
}
