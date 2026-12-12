package app.whereuat.group;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param maxGroupsPerUser product limit (design §6.3); the 11th join or create returns {@code GROUP_LIMIT_REACHED}
 * @param maxMembers       group size cap, a guardrail for fan-out cost (§9.2)
 * @param joinsPerMinute   per-user limit on join attempts
 */
@ConfigurationProperties("whereuat.groups")
public record GroupProperties(int maxGroupsPerUser, int maxMembers, int joinsPerMinute) {
}
