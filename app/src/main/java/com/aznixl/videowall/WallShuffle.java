package com.aznixl.videowall;

import java.util.*;

/** 按一次刷新前的完整快照分配视频，不访问 Android UI 或播放器。 */
final class WallShuffle {
    static final int FOLDER = 0, LIBRARY = 1, FAVORITES = 2;

    static final class Candidate {
        final String key, folder;
        final boolean favorite;
        Candidate(String key, String folder, boolean favorite) {
            this.key = key;
            this.folder = folder;
            this.favorite = favorite;
        }
    }

    static Map<Integer,String> plan(List<Candidate> pool, List<Candidate> current,
            boolean[] skip, int mode, Set<String> recent, Random random) {
        if (current.size() != skip.length || mode < FOLDER || mode > FAVORITES)
            throw new IllegalArgumentException();
        Set<String> seen = new HashSet<>();
        List<Integer> slots = new ArrayList<>();
        for (int i = 0; i < current.size(); i++) {
            seen.add(current.get(i).key);
            if (!skip[i]) slots.add(i);
        }
        Collections.shuffle(slots, random);
        Map<String,List<String>> fresh = new HashMap<>(), old = new HashMap<>();
        for (Candidate c : pool) {
            if (mode == FAVORITES && !c.favorite) continue;
            if (!seen.add(c.key)) continue;
            String group = mode == FOLDER ? c.folder : "";
            Map<String,List<String>> groups = recent.contains(c.key) ? old : fresh;
            groups.computeIfAbsent(group, k -> new ArrayList<>()).add(c.key);
        }
        Map<Integer,String> result = new LinkedHashMap<>();
        for (int i : slots) {
            String group = mode == FOLDER ? current.get(i).folder : "";
            List<String> options = fresh.get(group);
            if (options == null || options.isEmpty()) options = old.get(group);
            if (options == null || options.isEmpty()) continue;
            int last = options.size() - 1;
            Collections.swap(options, last, random.nextInt(last + 1));
            result.put(i, options.remove(last));
        }
        return result;
    }

    static int startMs(int duration, Random random) {
        if (duration < 10000) return 0;
        return random.nextInt(Math.min(duration - 5000, (int)(duration * .8)));
    }

    private WallShuffle() {}
}
