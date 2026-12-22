package io.jenkins.plugins.harbor.security;

import hudson.security.Permission;
import hudson.security.PermissionGroup;
import jenkins.model.Jenkins;

/**
 * Permissions that govern access to Harbor plugin configuration.
 *
 * <p>
 * {@link #CONFIGURE} is implied by {@link Jenkins#ADMINISTER}, so administrators always pass the
 * checks below. Matrix-based or role-based authorization strategies can grant it to a dedicated
 * group so that Harbor server records and the global waiting policy can be managed without
 * Overall/Administer.
 */
public final class HarborPermissions {

    /** Permission group shown in the authorization matrix UI. */
    public static final PermissionGroup GROUP = new PermissionGroup(HarborPermissions.class, Messages._Group());

    /**
     * Manage the Harbor global configuration and server records (global severity, timeout, poll
     * interval, webhook-secret requirement, and the Harbor server list). Implied by
     * {@link Jenkins#ADMINISTER}.
     */
    public static final Permission CONFIGURE =
            new Permission(GROUP, "ExtendHarborConfiguration", Messages._Configure(), Jenkins.ADMINISTER);

    private HarborPermissions() {}

    /**
     * @return {@code true} when the current security context may manage Harbor global configuration
     */
    public static boolean canConfigure() {
        Jenkins jenkins = Jenkins.getInstanceOrNull();
        return jenkins != null && (jenkins.hasPermission(Jenkins.ADMINISTER) || jenkins.hasPermission(CONFIGURE));
    }
}
