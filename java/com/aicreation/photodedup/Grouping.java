package com.aicreation.photodedup;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 把图片指纹按相似度阈值分组（并查集）。 */
public final class Grouping {
    private Grouping() {
    }

    public static class GroupItem {
        public final Fingerprint fp;
        public final float similarity;
        public final boolean best;

        public GroupItem(Fingerprint fp, float similarity, boolean best) {
            this.fp = fp;
            this.similarity = similarity;
            this.best = best;
        }
    }

    public static class Group {
        public int index;
        public long bestId;
        public double avgScore;
        public final List<GroupItem> items = new ArrayList<>();
    }

    public static List<Group> build(List<Fingerprint> all, float threshold) {
        int n = all.size();
        List<Group> result = new ArrayList<>();
        if (n < 2) {
            return result;
        }
        int[] parent = new int[n];
        int[] size = new int[n];
        for (int i = 0; i < n; i++) {
            parent[i] = i;
            size[i] = 1;
        }
        for (int i = 0; i < n; i++) {
            Fingerprint a = all.get(i);
            long pa = a.pHash;
            long da = a.dHash;
            long aa = a.aHash;
            int[] histA = a.hist;
            for (int j = i + 1; j < n; j++) {
                Fingerprint b = all.get(j);
                int dp = Long.bitCount(pa ^ b.pHash);
                if (Fingerprint.W_PHASH * (1f - dp / 64f) + (1f - Fingerprint.W_PHASH) < threshold) {
                    continue;
                }
                int dd = Long.bitCount(da ^ b.dHash);
                int dah = Long.bitCount(aa ^ b.aHash);
                float base = Fingerprint.W_PHASH * (1f - dp / 64f)
                        + Fingerprint.W_DHASH * (1f - dd / 64f)
                        + Fingerprint.W_AHASH * (1f - dah / 64f);
                if (base + Fingerprint.W_HIST < threshold) {
                    continue;
                }
                int[] histB = b.hist;
                int minSum = 0;
                for (int k = 0; k < 64; k++) {
                    int x = histA[k];
                    int y = histB[k];
                    minSum += x < y ? x : y;
                }
                float score = base + Fingerprint.W_HIST * Math.min(1f, minSum / 255f);
                if (score >= threshold) {
                    union(parent, size, i, j);
                }
            }
        }

        Map<Integer, List<Integer>> clusters = new HashMap<>();
        for (int i = 0; i < n; i++) {
            int root = find(parent, i);
            List<Integer> list = clusters.get(root);
            if (list == null) {
                list = new ArrayList<>();
                clusters.put(root, list);
            }
            list.add(i);
        }

        for (List<Integer> indices : clusters.values()) {
            if (indices.size() < 2) {
                continue;
            }
            int bestIdx = indices.get(0);
            for (int idx : indices) {
                Fingerprint f = all.get(idx);
                Fingerprint best = all.get(bestIdx);
                if (f.qualityScore > best.qualityScore
                        || (f.qualityScore == best.qualityScore && f.sharpness > best.sharpness)
                        || (f.qualityScore == best.qualityScore && f.sharpness == best.sharpness
                            && f.sizeBytes > best.sizeBytes)) {
                    bestIdx = idx;
                }
            }
            Fingerprint best = all.get(bestIdx);
            Group group = new Group();
            group.bestId = best.id;
            double sumScore = 0;
            int extraCount = 0;
            for (int idx : indices) {
                Fingerprint f = all.get(idx);
                boolean isBest = idx == bestIdx;
                float sim = isBest ? 1f : best.similarityTo(f);
                group.items.add(new GroupItem(f, sim, isBest));
                if (!isBest) {
                    sumScore += sim;
                    extraCount++;
                }
            }
            Collections.sort(group.items, new Comparator<GroupItem>() {
                @Override
                public int compare(GroupItem x, GroupItem y) {
                    if (x.best != y.best) {
                        return x.best ? -1 : 1;
                    }
                    int cmp = Float.compare(y.similarity, x.similarity);
                    if (cmp != 0) {
                        return cmp;
                    }
                    return Double.compare(y.fp.sharpness, x.fp.sharpness);
                }
            });
            double avg = extraCount > 0 ? sumScore / extraCount : 1.0;
            group.avgScore = Math.round(avg * 1000.0) / 10.0;
            result.add(group);
        }

        Collections.sort(result, new Comparator<Group>() {
            @Override
            public int compare(Group x, Group y) {
                int cmp = Integer.compare(y.items.size(), x.items.size());
                if (cmp != 0) {
                    return cmp;
                }
                cmp = Double.compare(y.avgScore, x.avgScore);
                if (cmp != 0) {
                    return cmp;
                }
                return Long.compare(x.bestId, y.bestId);
            }
        });
        for (int i = 0; i < result.size(); i++) {
            result.get(i).index = i + 1;
        }
        return result;
    }

    private static int find(int[] parent, int x) {
        while (parent[x] != x) {
            parent[x] = parent[parent[x]];
            x = parent[x];
        }
        return x;
    }

    private static void union(int[] parent, int[] size, int a, int b) {
        int ra = find(parent, a);
        int rb = find(parent, b);
        if (ra == rb) {
            return;
        }
        if (size[ra] < size[rb]) {
            int tmp = ra;
            ra = rb;
            rb = tmp;
        }
        parent[rb] = ra;
        size[ra] += size[rb];
    }

    public static int countGroupedImages(List<Group> groups) {
        int total = 0;
        for (Group g : groups) {
            total += g.items.size();
        }
        return total;
    }
}