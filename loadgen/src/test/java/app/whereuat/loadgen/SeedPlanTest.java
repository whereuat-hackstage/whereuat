package app.whereuat.loadgen;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SeedPlanTest {

    @ParameterizedTest
    @ValueSource(ints = {2, 3, 13, 1_000, 100_000})
    void respectsTheBackendLimits(int users) {
        var plan = SeedPlan.generate(users, 42);

        for (var group : plan.groups()) {
            assertThat(group.length).isBetween(SeedPlan.MIN_GROUP_SIZE, SeedPlan.MAX_GROUP_SIZE);
            assertThat(Arrays.stream(group).distinct().count()).as("members are distinct").isEqualTo(group.length);
        }
        assertThat(Arrays.stream(SeedPlan.groupsPerUser(users, plan.groups())).boxed().toList())
                .allSatisfy(count -> assertThat(count).isBetween(1, SeedPlan.MAX_GROUPS_PER_USER));
    }

    @Test
    void averagesMatchTheDesign() {
        var plan = SeedPlan.generate(100_000, 42);

        double averageSize = (double) plan.membershipCount() / plan.groups().size();
        double averageGroups = (double) plan.membershipCount() / plan.userCount();
        assertThat(averageSize).as("average group size").isBetween(5.5, 6.5);
        assertThat(averageGroups).as("average groups per user").isBetween(2.5, 3.5);
    }

    @Test
    void sameSeedGivesTheSameLayout() {
        var first = SeedPlan.generate(5_000, 7);
        var second = SeedPlan.generate(5_000, 7);

        assertThat(second.groups()).hasSameSizeAs(first.groups());
        for (int i = 0; i < first.groups().size(); i++) {
            assertThat(second.groups().get(i)).isEqualTo(first.groups().get(i));
        }
    }

    @Test
    void needsAtLeastTwoUsers() {
        assertThatThrownBy(() -> SeedPlan.generate(1, 42)).isInstanceOf(IllegalArgumentException.class);
    }
}
