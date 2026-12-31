package com.kurogane.dividend.data

/** Pending identity is not permission to attach quotes or another issuer to a holding. */
internal fun isIdentityQuarantined(status: String?): Boolean =
    status == "review_required" || status == "pending"
