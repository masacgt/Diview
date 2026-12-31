package com.kurogane.dividend.data

import com.kurogane.dividend.model.AcquisitionJpyBasis
import com.kurogane.dividend.model.PortfolioMath
import org.json.JSONObject

internal object AcquisitionJpyBasisCodec {
    const val KEY = "diviewAcquisitionJpyBasis"

    fun encode(value: AcquisitionJpyBasis): JSONObject = JSONObject().apply {
        require(value.isValidRecord())
        put("totalJpy", value.totalJpy)
        put("code", value.code)
        put("shares", value.shares)
        put("unitCostUsd", value.unitCostUsd)
        put("taxFreeShares", value.taxFreeShares)
        put("requiresReview", value.requiresReview)
    }

    fun decode(parent: JSONObject): AcquisitionJpyBasis? {
        if (!parent.has(KEY) || parent.isNull(KEY)) return null // legacy
        val json = requireNotNull(parent.optJSONObject(KEY)) { "取得円額バックアップの形式が正しくありません" }
        return AcquisitionJpyBasis(
            totalJpy = json.getDouble("totalJpy"),
            code = json.getString("code"),
            shares = requireNotNull(PortfolioMath.wholeShares(json.getDouble("shares"))),
            unitCostUsd = json.getDouble("unitCostUsd"),
            taxFreeShares = requireNotNull(PortfolioMath.wholeShares(json.getDouble("taxFreeShares"))),
            requiresReview = json.getBoolean("requiresReview")
        ).also { require(it.isValidRecord()) { "取得円額バックアップの値が正しくありません" } }
    }
}
