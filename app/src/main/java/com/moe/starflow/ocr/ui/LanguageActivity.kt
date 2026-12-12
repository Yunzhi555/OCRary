package com.moe.starflow.ocr.ui

import android.content.Intent
import android.content.res.ColorStateList
import android.os.Bundle
import android.view.ViewGroup
import android.widget.GridLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.isVisible
import com.google.android.material.color.MaterialColors
import com.moe.starflow.R
import com.moe.starflow.databinding.ActivityLanguageBinding
import com.moe.starflow.databinding.ItemLanguageBinding
import com.moe.starflow.ocr.model.ModelKind
import com.moe.starflow.ocr.model.ModelPack
import com.moe.starflow.ocr.model.ModelStore
import com.moe.starflow.ocr.model.OcrLanguage
import com.moe.starflow.ocr.model.RecResolution
import com.moe.starflow.utils.LogCollector
import android.widget.Toast

/**
 * 识别语言选择。
 *
 * 这页不是「存一个偏好」：PP-OCR 能认什么字完全由 rec 模型 + 字典决定，
 * 所以每张卡片都会实时算出「选它的话实际会用哪个模型、现在能不能用」，
 * 缺模型的语言会直接说缺什么，而不是等识别完给一屏乱码。
 */
class LanguageActivity : AppCompatActivity() {

    private lateinit var binding: ActivityLanguageBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityLanguageBinding.inflate(layoutInflater)
        setContentView(binding.root)
        UiKit.applyHeroInsets(this, binding.root, binding.hero)

        binding.btnBack.setOnClickListener { finish() }
        binding.btnModels.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        binding.autoCard.root.setOnClickListener { choose(OcrLanguage.AUTO) }
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    private fun render() {
        val packs = ModelStore.scan(this)[ModelKind.REC].orEmpty()
        val current = ModelStore.language(this)
        val active = ModelStore.rec(this, packs, current)

        binding.currentText.text = buildString {
            append("当前：").append(current.label)
            val pack = active.pack
            if (pack == null) append(" · 还没有识别模型")
            else {
                append(" · ").append(pack.name)
                if (!active.matched) append("（").append(active.note).append("）")
            }
        }

        bindAuto(
            pack = ModelStore.rec(this, packs, OcrLanguage.AUTO).pack,
            selected = current.isAuto,
        )

        binding.langGrid.removeAllViews()
        OcrLanguage.entries.filter { it.isConcrete }.forEach { item ->
            val row = buildCard(item, current, packs)
            binding.langGrid.addView(row.root, gridParams())
        }
    }

    private fun bindAuto(pack: ModelPack?, selected: Boolean) {
        val accent = ContextCompat.getColor(this, R.color.lang_auto)
        binding.autoCard.glyph.text = OcrLanguage.AUTO.glyph
        binding.autoCard.glyph.setTextColor(accent)
        binding.autoCard.glyph.backgroundTintList =
            ColorStateList.valueOf(ColorUtils.setAlphaComponent(accent, 0x24))
        binding.autoCard.desc.text = if (pack == null) {
            getString(R.string.language_auto_desc)
        } else {
            "当前会用 ${pack.name}"
        }
        styleCard(binding.autoCard.root, binding.autoCard.check, accent, selected)
    }

    private fun buildCard(item: OcrLanguage, current: OcrLanguage, packs: List<ModelPack>): ItemLanguageBinding {
        val row = ItemLanguageBinding.inflate(layoutInflater, binding.langGrid, false)
        val accent = accentOf(item)
        val resolution = ModelStore.rec(this, packs, item)

        row.glyph.text = item.glyph
        row.glyph.setTextColor(accent)
        row.glyph.backgroundTintList = ColorStateList.valueOf(ColorUtils.setAlphaComponent(accent, 0x24))
        row.name.text = item.label
        row.nativeName.text = item.native

        val (status, color) = statusOf(resolution)
        row.status.text = status
        row.status.setTextColor(color)

        styleCard(row.root, row.check, accent, current == item)
        row.root.setOnClickListener { choose(item) }
        return row
    }

    /** 卡片可用性：先用模型名，缺模型就直接说缺什么。 */
    private fun statusOf(resolution: RecResolution): Pair<String, Int> {
        val warn = MaterialColors.getColor(binding.root, com.google.android.material.R.attr.colorError, 0)
        val ok = ContextCompat.getColor(this, R.color.status_ok)
        val neutral = MaterialColors.getColor(binding.root, com.google.android.material.R.attr.colorOnSurfaceVariant, 0)
        return when {
            resolution.pack == null -> "还没有识别模型" to neutral
            !resolution.matched -> resolution.note to warn
            else -> "用 ${resolution.pack.name}" to ok
        }
    }

    private fun styleCard(
        card: com.google.android.material.card.MaterialCardView,
        check: android.widget.ImageView,
        accent: Int,
        selected: Boolean,
    ) {
        check.isVisible = selected
        check.imageTintList = ColorStateList.valueOf(accent)
        card.strokeWidth = dp(if (selected) 2 else 1)
        card.strokeColor = if (selected) accent else MaterialColors.getColor(
            card, com.google.android.material.R.attr.colorOutlineVariant, 0
        )
        card.setCardBackgroundColor(
            if (selected) ColorUtils.setAlphaComponent(accent, 0x14)
            else MaterialColors.getColor(card, com.google.android.material.R.attr.colorSurfaceContainer, 0)
        )
    }

    private fun choose(item: OcrLanguage) {
        ModelStore.setLanguage(this, item)
        val resolution = ModelStore.rec(this, lang = item)
        LogCollector.i(
            "Language",
            "选择语言 ${item.label}（${item.id}）→ ${resolution.pack?.name ?: "无模型"} · ${resolution.note}"
        )
        render()
        if (resolution.pack == null || !resolution.matched) {
            toast("已选${item.label}，但${resolution.note}")
        } else {
            toast("已切换为${item.label} · ${resolution.pack.name}")
        }
    }

    private fun accentOf(item: OcrLanguage): Int = UiKit.accentOf(this, item)

    /** 两列等宽：columnWeight = 1 + width = 0。 */
    private fun gridParams(): GridLayout.LayoutParams =
        GridLayout.LayoutParams(
            GridLayout.spec(GridLayout.UNDEFINED, 1f),
            GridLayout.spec(GridLayout.UNDEFINED, 1f),
        ).apply {
            width = 0
            height = ViewGroup.LayoutParams.WRAP_CONTENT
        }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
}
