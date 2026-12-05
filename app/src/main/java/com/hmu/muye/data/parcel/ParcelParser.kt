package com.hmu.muye.data.parcel

/**
 * 纯本地快递取件码解析器：
 * 覆盖菜鸟驿站、妈妈驿站、兔喜生活、丰巢、顺丰、京东、极兔及自定义正则规则；
 * 显式过滤验证码/登录动态码，防止误把短信验证码识别为取件码。
 */
object ParcelParser {

    data class ParsedParcel(
        val code: String,
        val station: String,
        val carrier: String,
    )

    private val PARCEL_KEYWORDS = listOf(
        "取件码", "提货码", "取货码", "取件号", "出库码", "取件密码",
        "驿站", "快递柜", "丰巢", "菜鸟", "菜鸟裹裹", "妈妈驿站", "兔喜",
        "熊猫快收", "速递易", "中邮速递易", "近邻宝", "多多买菜", "拼多多",
        "顺丰", "京东", "快递", "包裹", "快件", "自提点", "代收",
        "货架", "凭码", "已到", "已入库", "待取", "滞留",
    )

    private val OTP_BLOCK_KEYWORDS = listOf(
        "验证码", "校验码", "动态码", "动态密码", "登录密码", "确认码", "安全码", "支付密码",
        "切勿泄露", "请勿转发", "切勿告知", "打死不要说",
    )

    private val EXPLICIT_CODE_PREFIX = Regex(
        """(?:取件码|提货码|取货码|取件号|出库码|取件密码|凭取件码|凭码)\s*[是为：:【\[]?\s*([A-Za-z0-9][A-Za-z0-9\-*#]{2,18}(?:\s*[、,，]\s*[A-Za-z0-9][A-Za-z0-9\-*#]{2,18})*)\s*[】\]]?"""
    )

    private val CODE_PATTERNS = listOf(
        // 显式标注：取件码 / 提货码 / 取货码 / 凭码 后面紧跟的字母数字/连字符组合
        Regex("""(?:取件码|提货码|取货码|取件号|出库码|取件密码|凭取件码|凭码)\s*[是为：:【\[]?\s*([A-Za-z0-9][A-Za-z0-9\-*#]{2,18})\s*[】\]]?"""),
        // 常见货架格式：3-2-4082、A12-304、18-092、02-05-103、A1-2-304、2#03-15
        Regex("""(?<![\d.])([A-Za-z]?\d{1,3}[-#]\d{1,4}(?:[-#]\d{1,5})?)(?![\d.])"""),
        // 6-8 位纯数字快递柜取件码（需上下文已确认是快递通知）
        Regex("""(?<!\d)(\d{6,8})(?!\d)"""),
    )

    private val CARRIER_KEYWORDS = listOf(
        "顺丰" to "顺丰速运",
        "SF" to "顺丰速运",
        "京东" to "京东快递",
        "极兔" to "极兔速递",
        "圆通" to "圆通速递",
        "中通" to "中通快递",
        "申通" to "申通快递",
        "韵达" to "韵达快递",
        "邮政" to "中国邮政",
        "EMS" to "EMS",
        "德邦" to "德邦快递",
        "丹鸟" to "丹鸟物流",
        "丰网" to "丰网速运",
        "跨越" to "跨越速运",
        "众邮" to "众邮快递",
        "拼多多" to "拼多多",
        "菜鸟" to "菜鸟",
    )

    private val STATION_PATTERNS = listOf(
        Regex("""【([^】]{2,20})】"""),
        Regex("""\[([^\]]{2,20})\]"""),
    )

    fun parse(
        rawText: String,
        customRules: List<CustomParcelRule> = emptyList(),
    ): ParsedParcel? = parseAll(rawText, customRules).firstOrNull()

    /**
     * 解析文本中的全部取件码（支持单条短信含多个取件码，或多行粘贴多条短信）。
     */
    fun parseAll(
        rawText: String,
        customRules: List<CustomParcelRule> = emptyList(),
    ): List<ParsedParcel> {
        val raw = rawText.trim()
        if (raw.length < 6) return emptyList()

        // 多行粘贴时，先尝试逐行独立解析；若逐行解析已有结果则直接汇总返回
        val lines = raw.lines().map { it.trim() }.filter { it.length >= 6 }
        if (lines.size > 1) {
            val perLine = lines.flatMap { parseSingleSegment(it, customRules) }
            if (perLine.isNotEmpty()) {
                return perLine.distinctBy { "${it.code.uppercase()}|${it.station}" }
            }
        }
        return parseSingleSegment(raw.replace('\n', ' '), customRules)
            .distinctBy { "${it.code.uppercase()}|${it.station}" }
    }

    private fun parseSingleSegment(
        text: String,
        customRules: List<CustomParcelRule>,
    ): List<ParsedParcel> {
        if (text.length < 6) return emptyList()

        // 优先匹配用户自定义的驿站正则（组 1 或整段）
        for (rule in customRules) {
            val regex = runCatching { Regex(rule.pattern) }.getOrNull() ?: continue
            val matches = regex.findAll(text).mapNotNull { match ->
                val code = (match.groupValues.getOrNull(1)?.takeIf { it.isNotBlank() } ?: match.value).trim()
                if (code.length in 3..20) {
                    ParsedParcel(
                        code = code,
                        station = rule.stationLabel.ifBlank { detectStation(text) },
                        carrier = detectCarrier(text),
                    )
                } else null
            }.toList()
            if (matches.isNotEmpty()) return matches
        }

        val hasParcelSignal = PARCEL_KEYWORDS.any { text.contains(it, ignoreCase = true) }
        if (!hasParcelSignal) return emptyList()

        val looksLikeOtp = OTP_BLOCK_KEYWORDS.any { text.contains(it, ignoreCase = true) } &&
            !text.contains("驿站") && !text.contains("取件码") && !text.contains("快递柜") && !text.contains("丰巢")
        if (looksLikeOtp) return emptyList()

        val station = detectStation(text)
        val carrier = detectCarrier(text)

        // 1) 优先处理「取件码 3-2-4082、3-2-4083」这类并列多码
        val multiMatch = EXPLICIT_CODE_PREFIX.find(text)
        if (multiMatch != null) {
            val parts = multiMatch.groupValues[1]
                .split(Regex("""[、,，]"""))
                .map { it.trim() }
                .filter { isPlausibleCode(it, text) }
            if (parts.isNotEmpty()) {
                return parts.map { ParsedParcel(code = it, station = station, carrier = carrier) }
            }
        }

        // 2) 回退到通用模式：先试货架格式全量提取，再试纯数字快递柜码
        for (pattern in CODE_PATTERNS) {
            val candidates = pattern.findAll(text)
                .map { it.groupValues.getOrNull(1)?.trim().orEmpty() }
                .filter { isPlausibleCode(it, text) }
                .distinct()
                .toList()
            if (candidates.isNotEmpty()) {
                return candidates.map { ParsedParcel(code = it, station = station, carrier = carrier) }
            }
        }
        return emptyList()
    }

    private fun isPlausibleCode(candidate: String, fullText: String): Boolean {
        if (candidate.length < 3 || candidate.length > 20) return false
        if (candidate.all { it == '0' }) return false
        // 排除 11 位手机号（避免把驿站联系人电话当取件码）
        if (candidate.length == 11 && candidate.startsWith("1") && candidate.all { it.isDigit() }) return false
        // 排除日期片段（如 2026-11-24）
        if (Regex("""^20\d{2}-\d{1,2}-\d{1,2}$""").matches(candidate)) return false
        // 排除明显是尾号/客服电话/运单号/订单号的短串
        val idx = fullText.indexOf(candidate)
        if (idx > 0) {
            val prefix = fullText.substring(maxOf(0, idx - 6), idx)
            if (prefix.contains("尾号") ||
                prefix.contains("联系") ||
                prefix.contains("电话") ||
                prefix.contains("单号") ||
                prefix.contains("订单")
            ) {
                return false
            }
        }
        return true
    }

    private fun detectCarrier(text: String): String {
        for ((kw, name) in CARRIER_KEYWORDS) {
            if (text.contains(kw, ignoreCase = true)) return name
        }
        return ""
    }

    private fun detectStation(text: String): String {
        val known = listOf(
            "菜鸟驿站" to "菜鸟驿站",
            "菜鸟" to "菜鸟驿站",
            "妈妈驿站" to "妈妈驿站",
            "兔喜生活" to "兔喜生活",
            "兔喜" to "兔喜生活",
            "丰巢" to "丰巢快递柜",
            "顺丰快递柜" to "顺丰快递柜",
            "京东快递柜" to "京东快递柜",
            "多多买菜" to "多多买菜自提点",
            "熊猫快收" to "熊猫快收",
            "中邮速递易" to "速递易",
            "速递易" to "速递易",
            "近邻宝" to "近邻宝",
        )
        for (p in STATION_PATTERNS) {
            val tag = p.find(text)?.groupValues?.getOrNull(1)?.trim().orEmpty()
            if (tag.isNotBlank() &&
                !tag.contains("通知") &&
                !tag.contains("快递") &&
                !tag.contains("短信") &&
                tag != "菜鸟" &&
                tag != "丰巢" &&
                tag != "兔喜"
            ) {
                // 如 【龙子湖菜鸟驿站】 直接保留完整驿站名；若只是【多多买菜】这类简短品牌标签，交由 known 映射为规范名称
                if (known.any { (kw, _) -> tag.contains(kw, ignoreCase = true) && tag.length > kw.length } ||
                    tag.contains("驿站") ||
                    tag.contains("自提")
                ) {
                    return tag
                }
            }
        }
        for ((kw, label) in known) {
            if (text.contains(kw, ignoreCase = true)) return label
        }
        for (p in STATION_PATTERNS) {
            val tag = p.find(text)?.groupValues?.getOrNull(1)?.trim().orEmpty()
            if (tag.isNotBlank() && !tag.contains("通知")) return tag
        }
        return "校园驿站"
    }
}
