package com.kurogane.dividend

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertDoesNotExist
import androidx.compose.ui.test.assertExists
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kurogane.dividend.model.Category
import com.kurogane.dividend.model.Holding
import com.kurogane.dividend.model.StockFinancialProfile
import com.kurogane.dividend.ui.screens.PortfolioDiagnosisCard
import com.kurogane.dividend.ui.theme.KuroganeDividendTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PortfolioCoverageUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun actualDiagnosisCardDisplaysCoverageAndHidesGradeUntilComplete() {
        fun holding(code: String, price: Double = 1000.0, dps: Double = 100.0, category: Category = Category.JAPAN) = Holding(
            id=code,code=code,name=code,sector=code,market="東証",category=category,
            price=price,shares=100,acqPrice=1000.0,dps=dps,yieldRate=0.0,yoc=0.0,nextPayoutTiming="",
            nextPayoutAmount="",dividendMonths=(1..12).toList(),dividendType="",accountType="特定",dailyChange="",
            isPositive=true,financialProfile=StockFinancialProfile(payoutRatio=35.0,noCutYears=12,consecutiveYears=12)
        )
        val known=(1..10).map { i -> if(i<=5) holding("stock$i") else holding("stock$i",price=10_000_000.0,dps=1_000_000.0,category=Category.FUND) }
        val state=mutableStateOf(known+holding("unpriced",price=0.0))
        compose.setContent { KuroganeDividendTheme { PortfolioDiagnosisCard(state.value) } }
        compose.onNodeWithText("健全度: 判定保留").assertExists()
        compose.onNodeWithText("評価額 10/11件・年間配当 11/11件").assertExists()
        compose.onNodeWithText("健全度: S",substring=true).assertDoesNotExist()
        compose.runOnIdle { state.value=known }
        compose.onNodeWithText("健全度: S (94/100)").assertExists()
        compose.onNodeWithText("評価額 10/10件・年間配当 10/10件").assertExists()
    }
}
