/*
 * Xena: Android music player for S3 and WebDAV.
 * Copyright (C) 2026 Elnath Project. GPL-3.0-or-later: see the LICENSE file.
 */
package com.ciccarelli.xena.ui

import android.content.Context
import com.ciccarelli.xena.R
import com.ciccarelli.xena.source.Problem
import com.ciccarelli.xena.source.SourceException

/** Text to show for an error, in the phone's language (values/ and values-it/). */
fun Context.describe(e: Throwable): String {
    if (e !is SourceException) return getString(R.string.err_generic)
    val id = when (e.problem) {
        Problem.UNREACHABLE -> R.string.err_unreachable
        Problem.TIMEOUT -> R.string.err_timeout
        Problem.TLS -> R.string.err_tls
        Problem.CERT_NOT_SAVED -> R.string.err_cert_not_saved
        Problem.CERT_CHANGED -> R.string.err_cert_changed
        Problem.CERT_EXPIRED -> R.string.err_cert_expired
        Problem.CERT_NOT_YET_VALID -> R.string.err_cert_not_yet_valid
        Problem.NETWORK -> R.string.err_network
        Problem.UNREADABLE_RESPONSE -> R.string.err_unreadable_response
        Problem.RESPONSE_TOO_LARGE -> R.string.err_response_too_large
        Problem.LISTING_TOO_LONG -> R.string.err_listing_too_long
        Problem.S3_UNKNOWN_ACCESS_KEY -> R.string.err_s3_unknown_access_key
        Problem.S3_WRONG_SECRET -> R.string.err_s3_wrong_secret
        Problem.S3_ACCESS_DENIED -> R.string.err_s3_access_denied
        Problem.S3_NO_SUCH_BUCKET -> R.string.err_s3_no_such_bucket
        Problem.S3_CHECK_REGION -> R.string.err_s3_check_region
        Problem.S3_OTHER_ENDPOINT -> R.string.err_s3_other_endpoint
        Problem.S3_FORBIDDEN -> R.string.err_s3_forbidden
        Problem.NOT_FOUND -> R.string.err_not_found
        Problem.SERVER_ERROR -> R.string.err_server
        Problem.DAV_AUTH -> R.string.err_dav_auth
        Problem.DAV_FORBIDDEN -> R.string.err_dav_forbidden
        Problem.DAV_NOT_FOUND -> R.string.err_dav_not_found
        Problem.DAV_NOT_WEBDAV -> R.string.err_dav_not_webdav
        Problem.DAV_REDIRECT -> R.string.err_dav_redirect
        Problem.DAV_NOT_MULTISTATUS -> R.string.err_dav_not_multistatus
        Problem.DAV_HTTPS_ONLY -> R.string.err_dav_https_only
        Problem.DAV_BAD_URL -> R.string.err_dav_bad_url
        Problem.LOCAL_ACCESS -> R.string.err_local_access
        Problem.LOCAL_NOT_FOUND -> R.string.err_local_not_found
    }
    return getString(id, *e.args)
}
