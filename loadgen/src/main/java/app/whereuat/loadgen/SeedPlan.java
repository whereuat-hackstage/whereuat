package app.whereuat.loadgen;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

/**
 * Who is in which group, as user indexes (design §17.2): groups of 2–12 members (about 6 on average),
 * 1–10 groups per user (about 3 on average). The first member of each group is its owner.
 * Pure and deterministic for a given seed, so it's tested without Redis.
 */
record SeedPlan(int userCount, List<int[]> groups) {
    static final int MIN_GROUP_SIZE = 2;
    static final int MAX_GROUP_SIZE = 12;
    static final int MAX_GROUPS_PER_USER = 10;

    static SeedPlan generate(int userCount, long seed) {
        if (userCount < MIN_GROUP_SIZE) {
            throw new IllegalArgumentException("Need at least " + MIN_GROUP_SIZE + " users");
        }
        var random = new Random(seed);
        // How many groups each user should end up in; skewed so most users have a few and some have many.
        var remaining = new int[userCount];
        // Users that still need a group, kept in an array so picking and removing are O(1).
        var pool = new int[userCount];
        for (int user = 0; user < userCount; user++) {
            remaining[user] = 1 + (int) (MAX_GROUPS_PER_USER * Math.pow(random.nextDouble(), 2.6));
            pool[user] = user;
        }
        int poolSize = userCount;
        var groups = new ArrayList<int[]>();
        while (poolSize >= MIN_GROUP_SIZE) {
            int size = Math.min(MIN_GROUP_SIZE + (int) ((MAX_GROUP_SIZE - MIN_GROUP_SIZE + 1)
                    * Math.pow(random.nextDouble(), 1.4)), poolSize);
            // Partial Fisher-Yates: move `size` distinct random users to the front of the pool.
            for (int i = 0; i < size; i++) {
                swap(pool, i, i + random.nextInt(poolSize - i));
            }
            var members = new int[size];
            System.arraycopy(pool, 0, members, 0, size);
            groups.add(members);
            // Remove users whose quota is used up, from the back so earlier positions stay valid.
            for (int i = size - 1; i >= 0; i--) {
                if (--remaining[pool[i]] == 0) {
                    swap(pool, i, --poolSize);
                }
            }
        }
        // One user can be left over with nobody to group with; make sure they're in at least one group.
        if (poolSize == 1 && groupsPerUser(userCount, groups)[pool[0]] == 0) {
            addToAnyGroup(pool[0], groups);
        }
        return new SeedPlan(userCount, List.copyOf(groups));
    }

    /** Number of groups each user is in. */
    static int[] groupsPerUser(int userCount, List<int[]> groups) {
        var counts = new int[userCount];
        for (var group : groups) {
            for (int user : group) {
                counts[user]++;
            }
        }
        return counts;
    }

    int membershipCount() {
        return groups.stream().mapToInt(group -> group.length).sum();
    }

    /** Adds a user who is in no group yet to the first group with room. */
    private static void addToAnyGroup(int user, List<int[]> groups) {
        for (int i = 0; i < groups.size(); i++) {
            var group = groups.get(i);
            if (group.length < MAX_GROUP_SIZE) {
                var grown = Arrays.copyOf(group, group.length + 1);
                grown[group.length] = user;
                groups.set(i, grown);
                return;
            }
        }
    }

    private static void swap(int[] array, int i, int j) {
        int tmp = array[i];
        array[i] = array[j];
        array[j] = tmp;
    }
}
