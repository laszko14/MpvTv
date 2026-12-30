package `is`.xyz.mpv.smb

import androidx.annotation.StringRes
import `is`.xyz.mpv.R

/**
 * The computers that can be configured, each has its own settings and connection.
 *
 * @param key name of its settings and of the key that encrypts the password
 * @param urlPrefix comes before the share in URLs. '@' can't be confused with a share, there it's encoded.
 */
enum class SmbComputer(
    val key: String,
    val urlPrefix: String,
    @param:StringRes val title: Int,
    @param:StringRes val hostHint: Int,
    @param:StringRes val notConfigured: Int,
    @param:StringRes val connectError: Int,
) {
    /** In the same network. Saved URLs are from before there were others, so it has no prefix. */
    HOME("smb", "", R.string.action_open_smb, R.string.smb_host_hint,
        R.string.smb_not_configured, R.string.smb_error_connect),
    /** Somewhere else, reached through a VPN such as Tailscale */
    CLOUD("smb_cloud", "@cloud/", R.string.action_open_smb_cloud, R.string.smb_cloud_host_hint,
        R.string.smb_cloud_not_configured, R.string.smb_cloud_error_connect),
}
