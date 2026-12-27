package com.experiment.callingvoicetest

/**
 * 태블릿 로컬 디바이스에 저장되는 손님 발화 이해 및 응대 규칙 모델.
 * - CLARIFY: 모호한 요청에 대해 되묻기 (예: "소주 하나 주세요" -> "무슨 소주를 드릴까요?")
 * - CONFIRM: 구체적 품목/요청 확인 (예: "참이슬 하나 주세요" -> "참이슬 하나요?")
 * - DIRECT_REPLY: 매장 안내/인사 등 즉시 답변 (예: "화장실 어디예요" -> 위치 안내)
 */
data class LocalVoiceRule(
    val id: Long = 0,
    val category: String,
    val actionType: String,
    val triggerPatterns: String,
    val standardItem: String,
    val clarifyOptions: String = "",
    val promptSpeech: String,
    val completeSpeech: String = "",
    val unit: String = ""
) {
    fun patternList(): List<String> {
        return triggerPatterns.split(",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
    }

    fun optionList(): List<String> {
        return clarifyOptions.split(",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
    }

    companion object {
        const val ACTION_CLARIFY = "CLARIFY"
        const val ACTION_CONFIRM = "CONFIRM"
        const val ACTION_DIRECT_REPLY = "DIRECT_REPLY"
    }
}

/**
 * 로컬 디바이스 초기 탑재용 110+ 손님 발화 패턴 및 응대 사전.
 */
object DefaultVoiceScripts {

    val INITIAL_RULES: List<LocalVoiceRule> = listOf(
        // =====================================================
        // 1. 되묻기 규칙 (CLARIFY) - 14개
        // =====================================================
        LocalVoiceRule(
            category = "주류",
            actionType = LocalVoiceRule.ACTION_CLARIFY,
            triggerPatterns = "소주 하나 주세요,소주 주세요,소주 한 병,소주 한병,소주 하나,소주,쐬주",
            standardItem = "소주",
            clarifyOptions = "참이슬,처음처럼,새로,진로,청하",
            promptSpeech = "무슨 소주를 드릴까요?",
            unit = "병"
        ),
        LocalVoiceRule(
            category = "주류",
            actionType = LocalVoiceRule.ACTION_CLARIFY,
            triggerPatterns = "맥주 하나 주세요,맥주 주세요,맥주 한 병,맥주 한병,맥주 하나,맥주",
            standardItem = "맥주",
            clarifyOptions = "카스,테라,켈리,클라우드,생맥주",
            promptSpeech = "무슨 맥주를 드릴까요?",
            unit = "병"
        ),
        LocalVoiceRule(
            category = "주류",
            actionType = LocalVoiceRule.ACTION_CLARIFY,
            triggerPatterns = "막걸리 주세요,막걸리 하나 주세요,막걸리 하나,막걸리,탁주,동동주",
            standardItem = "막걸리",
            clarifyOptions = "장수막걸리,지평막걸리",
            promptSpeech = "장수막걸리로 드릴까요, 지평막걸리로 드릴까요?",
            unit = "병"
        ),
        LocalVoiceRule(
            category = "식사/면류",
            actionType = LocalVoiceRule.ACTION_CLARIFY,
            triggerPatterns = "냉면 하나 주세요,냉면 주세요,냉면 하나요,냉면 하나,냉면",
            standardItem = "냉면",
            clarifyOptions = "물냉면,비빔냉면",
            promptSpeech = "물냉면으로 드릴까요, 비빔냉면으로 드릴까요?",
            unit = "그릇"
        ),
        LocalVoiceRule(
            category = "식사/면류",
            actionType = LocalVoiceRule.ACTION_CLARIFY,
            triggerPatterns = "찌개 하나 주세요,찌개 주세요,찌개 하나,찌개",
            standardItem = "찌개",
            clarifyOptions = "된장찌개,김치찌개",
            promptSpeech = "된장찌개로 드릴까요, 김치찌개로 드릴까요?",
            unit = "개"
        ),
        LocalVoiceRule(
            category = "음료",
            actionType = LocalVoiceRule.ACTION_CLARIFY,
            triggerPatterns = "음료수 주세요,음료수 하나 주세요,음료수 하나,음료수,음료,탄산음료,탄산",
            standardItem = "음료수",
            clarifyOptions = "코카콜라,제로콜라,사이다,환타",
            promptSpeech = "무슨 음료수로 드릴까요?",
            unit = "캔"
        ),
        LocalVoiceRule(
            category = "음료",
            actionType = LocalVoiceRule.ACTION_CLARIFY,
            triggerPatterns = "콜라 하나 주세요,콜라 주세요,콜라 한 캔,콜라 하나,콜라",
            standardItem = "콜라",
            clarifyOptions = "코카콜라,제로콜라,펩시",
            promptSpeech = "일반 콜라로 드릴까요, 제로 콜라로 드릴까요?",
            unit = "캔"
        ),
        LocalVoiceRule(
            category = "고기류",
            actionType = LocalVoiceRule.ACTION_CLARIFY,
            triggerPatterns = "고기 추가요,고기 더 주세요,고기 주세요,고기 하나,고기",
            standardItem = "고기",
            clarifyOptions = "삼겹살,목살,항정살,꼬들살,양념뽈살,관자살,생갈비,양념갈비,모듬구이",
            promptSpeech = "어떤 고기로 드릴까요?",
            unit = "인분"
        ),
        LocalVoiceRule(
            category = "음료",
            actionType = LocalVoiceRule.ACTION_CLARIFY,
            triggerPatterns = "물 좀 주세요,물 주세요,물 하나 주세요,물 좀,물 더 주세요,물병",
            standardItem = "물",
            clarifyOptions = "시원한 물,따뜻한 물,얼음물",
            promptSpeech = "시원한 생수로 드릴까요, 따뜻한 물로 드릴까요?",
            unit = "병"
        ),
        LocalVoiceRule(
            category = "비품/식기",
            actionType = LocalVoiceRule.ACTION_CLARIFY,
            triggerPatterns = "잔 좀 주세요,잔 주세요,술잔 주세요,잔 더 주세요,컵 좀 주세요,컵 주세요",
            standardItem = "잔",
            clarifyOptions = "소주잔,맥주잔,얼음컵,물컵",
            promptSpeech = "소주잔으로 드릴까요, 맥주잔으로 드릴까요?",
            unit = "개"
        ),
        LocalVoiceRule(
            category = "식사/면류",
            actionType = LocalVoiceRule.ACTION_CLARIFY,
            triggerPatterns = "국수 주세요,국수 하나 주세요,국수 하나,국수",
            standardItem = "국수",
            clarifyOptions = "열무국수,묵사발",
            promptSpeech = "열무국수로 드릴까요, 묵사발로 드릴까요?",
            unit = "그릇"
        ),
        LocalVoiceRule(
            category = "서비스",
            actionType = LocalVoiceRule.ACTION_CLARIFY,
            triggerPatterns = "불 좀 봐주세요,불 조절 좀 해주세요,불 조절,불 좀",
            standardItem = "불조절",
            clarifyOptions = "불 세게,불 약하게,숯불추가,숯불빼기",
            promptSpeech = "불을 올려드릴까요, 줄여드릴까요?",
            unit = ""
        ),
        LocalVoiceRule(
            category = "서비스",
            actionType = LocalVoiceRule.ACTION_CLARIFY,
            triggerPatterns = "계산할게요,계산해 주세요,계산이요,계산 도와주세요,계산요청,계산,얼마예요",
            standardItem = "계산요청",
            clarifyOptions = "카드결제,현금결제",
            promptSpeech = "카드 결제이신가요, 현금 결제이신가요?",
            unit = ""
        ),
        LocalVoiceRule(
            category = "식사/면류",
            actionType = LocalVoiceRule.ACTION_CLARIFY,
            triggerPatterns = "면 사리 주세요,라면 사리,사리 주세요",
            standardItem = "라면사리",
            clarifyOptions = "라면,짜파게티",
            promptSpeech = "일반 라면으로 드릴까요, 짜파게티로 드릴까요?",
            unit = "개"
        ),

        // =====================================================
        // 2. 주류 확인 주문 (CONFIRM) - 13개
        // =====================================================
        LocalVoiceRule(
            category = "주류",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "참이슬 하나 주세요,참이슬 주세요,참이슬 한 병,참이슬 하나,참이슬,이슬이",
            standardItem = "참이슬",
            promptSpeech = "참이슬 {qty_say}?",
            completeSpeech = "참이슬 {qty_text} 바로 가져다 드리겠습니다.",
            unit = "병"
        ),
        LocalVoiceRule(
            category = "주류",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "처음처럼 하나 주세요,처음처럼 주세요,처음처럼 한 병,처음처럼 하나,처음처럼",
            standardItem = "처음처럼",
            promptSpeech = "처음처럼 {qty_say}?",
            completeSpeech = "처음처럼 {qty_text} 바로 가져다 드리겠습니다.",
            unit = "병"
        ),
        LocalVoiceRule(
            category = "주류",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "새로 하나 주세요,새로 주세요,새로 한 병,새로 소주,새로 하나,새로",
            standardItem = "새로",
            promptSpeech = "새로 {qty_say}?",
            completeSpeech = "새로 {qty_text} 바로 가져다 드리겠습니다.",
            unit = "병"
        ),
        LocalVoiceRule(
            category = "주류",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "진로 하나 주세요,진로 주세요,진로 한 병,진로이즈백,진로골드,진로",
            standardItem = "진로",
            promptSpeech = "진로 {qty_say}?",
            completeSpeech = "진로 {qty_text} 바로 가져다 드리겠습니다.",
            unit = "병"
        ),
        LocalVoiceRule(
            category = "주류",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "청하 하나 주세요,청하 주세요,별빛청하,청하 하나,청하",
            standardItem = "청하",
            promptSpeech = "청하 {qty_say}?",
            completeSpeech = "청하 {qty_text} 바로 가져다 드리겠습니다.",
            unit = "병"
        ),
        LocalVoiceRule(
            category = "주류",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "카스 하나 주세요,카스 주세요,카스 한 병,카스 하나,카스",
            standardItem = "카스",
            promptSpeech = "카스 {qty_say}?",
            completeSpeech = "카스 {qty_text} 시원하게 가져다 드리겠습니다.",
            unit = "병"
        ),
        LocalVoiceRule(
            category = "주류",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "테라 하나 주세요,테라 주세요,테라 한 병,테라 하나,테라",
            standardItem = "테라",
            promptSpeech = "테라 {qty_say}?",
            completeSpeech = "테라 {qty_text} 시원하게 가져다 드리겠습니다.",
            unit = "병"
        ),
        LocalVoiceRule(
            category = "주류",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "켈리 하나 주세요,켈리 주세요,켈리 한 병,켈리 하나,켈리",
            standardItem = "켈리",
            promptSpeech = "켈리 {qty_say}?",
            completeSpeech = "켈리 {qty_text} 시원하게 가져다 드리겠습니다.",
            unit = "병"
        ),
        LocalVoiceRule(
            category = "주류",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "클라우드 주세요,클라우드 하나 주세요,클라우드",
            standardItem = "클라우드",
            promptSpeech = "클라우드 {qty_say}?",
            completeSpeech = "클라우드 {qty_text} 가져다 드리겠습니다.",
            unit = "병"
        ),
        LocalVoiceRule(
            category = "주류",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "생맥주 주세요,생맥주 하나,생맥,크림생맥,맥주 오백,맥주 500",
            standardItem = "생맥주",
            promptSpeech = "생맥주 {qty_say}?",
            completeSpeech = "생맥주 {qty_text} 바로 따라 드리겠습니다.",
            unit = "잔"
        ),
        LocalVoiceRule(
            category = "주류",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "장수막걸리 주세요,장수막걸리,장수 막걸리",
            standardItem = "장수막걸리",
            promptSpeech = "장수막걸리 {qty_say}?",
            completeSpeech = "장수막걸리 {qty_text} 가져다 드리겠습니다.",
            unit = "병"
        ),
        LocalVoiceRule(
            category = "주류",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "지평막걸리 주세요,지평막걸리,지평 막걸리",
            standardItem = "지평막걸리",
            promptSpeech = "지평막걸리 {qty_say}?",
            completeSpeech = "지평막걸리 {qty_text} 가져다 드리겠습니다.",
            unit = "병"
        ),
        LocalVoiceRule(
            category = "주류",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "하이볼 주세요,하이볼 하나,산토리 하이볼,하이볼",
            standardItem = "하이볼",
            promptSpeech = "하이볼 {qty_say}?",
            completeSpeech = "하이볼 {qty_text} 준비해 드리겠습니다.",
            unit = "잔"
        ),

        // =====================================================
        // 3. 고기류 확인 주문 (CONFIRM) - 10개
        // =====================================================
        LocalVoiceRule(
            category = "고기류",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "삼겹살 주세요,삼겹살 추가,삼겹살,생삼겹,숙성삼겹,삼겹",
            standardItem = "삼겹살",
            promptSpeech = "삼겹살 {qty_say}?",
            completeSpeech = "삼겹살 {qty_text} 바로 준비해 드리겠습니다.",
            unit = "인분"
        ),
        LocalVoiceRule(
            category = "고기류",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "목살 주세요,목살 추가,목살,생목살,스테이크목살",
            standardItem = "목살",
            promptSpeech = "목살 {qty_say}?",
            completeSpeech = "목살 {qty_text} 바로 준비해 드리겠습니다.",
            unit = "인분"
        ),
        LocalVoiceRule(
            category = "고기류",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "항정살 주세요,항정살,항정,천겹살",
            standardItem = "항정살",
            promptSpeech = "항정살 {qty_say}?",
            completeSpeech = "항정살 {qty_text} 준비해 드리겠습니다.",
            unit = "인분"
        ),
        LocalVoiceRule(
            category = "고기류",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "꼬들살 주세요,꼬들살,꼬들,덜미살,뒷목살",
            standardItem = "꼬들살",
            promptSpeech = "꼬들살 {qty_say}?",
            completeSpeech = "꼬들살 {qty_text} 준비해 드리겠습니다.",
            unit = "인분"
        ),
        LocalVoiceRule(
            category = "고기류",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "양념뽈살 주세요,양념뽈살,양념 뽈살,뽈살,양념볼살,볼살",
            standardItem = "양념뽈살",
            promptSpeech = "양념뽈살 {qty_say}?",
            completeSpeech = "양념뽈살 {qty_text} 준비해 드리겠습니다.",
            unit = "인분"
        ),
        LocalVoiceRule(
            category = "고기류",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "관자살 주세요,관자살,관자,키조개관자,키조개 관자",
            standardItem = "관자살",
            promptSpeech = "관자살 {qty_say}?",
            completeSpeech = "관자살 {qty_text} 준비해 드리겠습니다.",
            unit = "인분"
        ),
        LocalVoiceRule(
            category = "고기류",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "생갈비 주세요,생갈비,생 갈비,돼지생갈비",
            standardItem = "생갈비",
            promptSpeech = "생갈비 {qty_say}?",
            completeSpeech = "생갈비 {qty_text} 준비해 드리겠습니다.",
            unit = "인분"
        ),
        LocalVoiceRule(
            category = "고기류",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "양념갈비 주세요,양념갈비,양념 갈비,돼지갈비,갈비 주세요,갈비",
            standardItem = "양념갈비",
            promptSpeech = "양념갈비 {qty_say}?",
            completeSpeech = "양념갈비 {qty_text} 준비해 드리겠습니다.",
            unit = "인분"
        ),
        LocalVoiceRule(
            category = "고기류",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "모듬구이 주세요,모듬구이,고기모듬,모듬세트,모듬,모둠",
            standardItem = "모듬구이",
            promptSpeech = "모듬구이 {qty_say}?",
            completeSpeech = "모듬구이 {qty_text} 준비해 드리겠습니다.",
            unit = "인분"
        ),
        LocalVoiceRule(
            category = "고기류",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "돼지껍데기 주세요,돼지껍데기,껍데기",
            standardItem = "돼지껍데기",
            promptSpeech = "돼지껍데기 {qty_say}?",
            completeSpeech = "돼지껍데기 {qty_text} 준비해 드리겠습니다.",
            unit = "인분"
        ),
        LocalVoiceRule(
            category = "고기류",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "차돌박이 주세요,차돌박이,차돌",
            standardItem = "차돌박이",
            promptSpeech = "차돌박이 {qty_say}?",
            completeSpeech = "차돌박이 {qty_text} 준비해 드리겠습니다.",
            unit = "인분"
        ),
        LocalVoiceRule(
            category = "고기류",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "우삼겹 주세요,우삼겹,업진살",
            standardItem = "우삼겹",
            promptSpeech = "우삼겹 {qty_say}?",
            completeSpeech = "우삼겹 {qty_text} 준비해 드리겠습니다.",
            unit = "인분"
        ),
        LocalVoiceRule(
            category = "고기류",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "가브리살 주세요,가브리살,등겹살",
            standardItem = "가브리살",
            promptSpeech = "가브리살 {qty_say}?",
            completeSpeech = "가브리살 {qty_text} 준비해 드리겠습니다.",
            unit = "인분"
        ),

        // =====================================================
        // 4. 식사 / 사이드 확인 주문 (CONFIRM) - 14개
        // =====================================================
        LocalVoiceRule(
            category = "식사/면류",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "계란찜 하나 주세요,계란찜 주세요,계란찜,달걀찜,계란탕",
            standardItem = "계란찜",
            promptSpeech = "계란찜 {qty_say}?",
            completeSpeech = "계란찜 {qty_text} 따뜻하게 올려드리겠습니다.",
            unit = "개"
        ),
        LocalVoiceRule(
            category = "식사/면류",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "된장찌개 주세요,된장찌개,된장국,된찌",
            standardItem = "된장찌개",
            promptSpeech = "된장찌개 {qty_say}?",
            completeSpeech = "된장찌개 {qty_text} 끓여서 올리겠습니다.",
            unit = "개"
        ),
        LocalVoiceRule(
            category = "식사/면류",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "김치찌개 주세요,김치찌개,김찌",
            standardItem = "김치찌개",
            promptSpeech = "김치찌개 {qty_say}?",
            completeSpeech = "김치찌개 {qty_text} 끓여서 올리겠습니다.",
            unit = "개"
        ),
        LocalVoiceRule(
            category = "식사/면류",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "물냉면 하나 주세요,물냉면 주세요,물냉면,물냉",
            standardItem = "물냉면",
            promptSpeech = "물냉면 {qty_say}?",
            completeSpeech = "물냉면 {qty_text} 시원하게 준비해 드리겠습니다.",
            unit = "그릇"
        ),
        LocalVoiceRule(
            category = "식사/면류",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "비빔냉면 하나 주세요,비빔냉면 주세요,비빔냉면,비냉",
            standardItem = "비빔냉면",
            promptSpeech = "비빔냉면 {qty_say}?",
            completeSpeech = "비빔냉면 {qty_text} 준비해 드리겠습니다.",
            unit = "그릇"
        ),
        LocalVoiceRule(
            category = "식사/면류",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "열무국수 주세요,열무국수,열무냉면",
            standardItem = "열무국수",
            promptSpeech = "열무국수 {qty_say}?",
            completeSpeech = "열무국수 {qty_text} 시원하게 내어드리겠습니다.",
            unit = "그릇"
        ),
        LocalVoiceRule(
            category = "식사/면류",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "묵사발 주세요,묵사발,도토리묵사발,묵국수",
            standardItem = "묵사발",
            promptSpeech = "묵사발 {qty_say}?",
            completeSpeech = "묵사발 {qty_text} 시원하게 내어드리겠습니다.",
            unit = "그릇"
        ),
        LocalVoiceRule(
            category = "식사/면류",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "공기밥 주세요,공기밥 하나 주세요,공기밥,공깃밥,밥 하나,밥 두개,쌀밥",
            standardItem = "공기밥",
            promptSpeech = "공기밥 {qty_say}?",
            completeSpeech = "공기밥 {qty_text} 바로 가져다 드리겠습니다.",
            unit = "개"
        ),
        LocalVoiceRule(
            category = "식사/면류",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "볶음밥 주세요,볶음밥 하나,밥 볶아주세요,밥 볶아줘,볶음밥",
            standardItem = "볶음밥",
            promptSpeech = "볶음밥 {qty_say}?",
            completeSpeech = "볶음밥 {qty_text} 준비해 드리겠습니다.",
            unit = "인분"
        ),
        LocalVoiceRule(
            category = "식사/면류",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "라면 주세요,라면 하나,해물라면,신라면,라면",
            standardItem = "라면",
            promptSpeech = "라면 {qty_say}?",
            completeSpeech = "라면 {qty_text} 맛있게 끓여서 드리겠습니다.",
            unit = "개"
        ),
        LocalVoiceRule(
            category = "식사/면류",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "짜파게티 주세요,짜파게티,짜장라면",
            standardItem = "짜파게티",
            promptSpeech = "짜파게티 {qty_say}?",
            completeSpeech = "짜파게티 {qty_text} 준비해 드리겠습니다.",
            unit = "개"
        ),
        LocalVoiceRule(
            category = "식사/면류",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "누룽지 주세요,누룽지,숭늉,누룽지탕",
            standardItem = "누룽지",
            promptSpeech = "누룽지 {qty_say}?",
            completeSpeech = "누룽지 {qty_text} 따뜻하게 가져다 드리겠습니다.",
            unit = "개"
        ),
        LocalVoiceRule(
            category = "식사/면류",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "소세지 주세요,소시지,소시지 추가",
            standardItem = "소시지",
            promptSpeech = "소시지 {qty_say}?",
            completeSpeech = "소시지 {qty_text} 준비해 드리겠습니다.",
            unit = "개"
        ),
        LocalVoiceRule(
            category = "식사/면류",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "떡사리 주세요,떡 추가,구워먹는 떡,치즈떡",
            standardItem = "구워먹는떡",
            promptSpeech = "구워먹는 떡 {qty_say}?",
            completeSpeech = "구워먹는 떡 {qty_text} 가져다 드리겠습니다.",
            unit = "개"
        ),

        // =====================================================
        // 5. 음료 / 물 확인 주문 (CONFIRM) - 9개
        // =====================================================
        LocalVoiceRule(
            category = "음료",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "코카콜라 주세요,코카콜라,일반 콜라,오리지널 콜라,코카",
            standardItem = "코카콜라",
            promptSpeech = "코카콜라 {qty_say}?",
            completeSpeech = "코카콜라 {qty_text} 시원하게 가져다 드리겠습니다.",
            unit = "캔"
        ),
        LocalVoiceRule(
            category = "음료",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "제로콜라 주세요,제로콜라,제로 콜라,코카제로,펩시제로,제로",
            standardItem = "제로콜라",
            promptSpeech = "제로콜라 {qty_say}?",
            completeSpeech = "제로콜라 {qty_text} 시원하게 가져다 드리겠습니다.",
            unit = "캔"
        ),
        LocalVoiceRule(
            category = "음료",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "펩시 주세요,펩시,펩시콜라",
            standardItem = "펩시",
            promptSpeech = "펩시 콜라 {qty_say}?",
            completeSpeech = "펩시 콜라 {qty_text} 가져다 드리겠습니다.",
            unit = "캔"
        ),
        LocalVoiceRule(
            category = "음료",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "사이다 주세요,사이다 하나,칠성사이다,스프라이트,사이다",
            standardItem = "사이다",
            promptSpeech = "사이다 {qty_say}?",
            completeSpeech = "사이다 {qty_text} 시원하게 가져다 드리겠습니다.",
            unit = "캔"
        ),
        LocalVoiceRule(
            category = "음료",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "환타 주세요,환타,오렌지환타,파인환타,미린다",
            standardItem = "환타",
            promptSpeech = "환타 {qty_say}?",
            completeSpeech = "환타 {qty_text} 시원하게 가져다 드리겠습니다.",
            unit = "캔"
        ),
        LocalVoiceRule(
            category = "음료",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "시원한 물 주세요,시원한 물,생수 주세요,생수,냉수,찬물,차가운 물",
            standardItem = "시원한 물",
            promptSpeech = "시원한 생수 {qty_text} 드릴까요?",
            completeSpeech = "시원한 생수 바로 가져다 드리겠습니다.",
            unit = "병"
        ),
        LocalVoiceRule(
            category = "음료",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "따뜻한 물 주세요,따뜻한 물,뜨거운 물,미지근한 물,온수",
            standardItem = "따뜻한 물",
            promptSpeech = "따뜻한 물 갖다드릴까요?",
            completeSpeech = "따뜻한 물 바로 가져다 드리겠습니다.",
            unit = "컵"
        ),
        LocalVoiceRule(
            category = "음료",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "얼음물 주세요,얼음물,얼음 물",
            standardItem = "얼음물",
            promptSpeech = "얼음물 갖다드릴까요?",
            completeSpeech = "얼음물 시원하게 가져다 드리겠습니다.",
            unit = "병"
        ),
        LocalVoiceRule(
            category = "음료",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "토닉워터 주세요,토닉워터,토닉,레몬 슬라이스",
            standardItem = "토닉워터",
            promptSpeech = "토닉워터 {qty_say}?",
            completeSpeech = "토닉워터 {qty_text} 준비해 드리겠습니다.",
            unit = "병"
        ),

        // =====================================================
        // 6. 비품 / 식기 요청 (CONFIRM) - 18개
        // =====================================================
        LocalVoiceRule(
            category = "비품/식기",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "앞치마 주세요,앞치마 하나,일회용 앞치마,앞치마",
            standardItem = "앞치마",
            promptSpeech = "앞치마 {qty_text} 갖다드릴까요?",
            completeSpeech = "앞치마 {qty_text} 바로 가져다 드리겠습니다.",
            unit = "개"
        ),
        LocalVoiceRule(
            category = "비품/식기",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "물티슈 주세요,물티슈 좀,물수건,물티슈",
            standardItem = "물티슈",
            promptSpeech = "물티슈 {qty_text} 갖다드릴까요?",
            completeSpeech = "물티슈 {qty_text} 바로 가져다 드리겠습니다.",
            unit = "개"
        ),
        LocalVoiceRule(
            category = "비품/식기",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "휴지 주세요,휴지 좀,냅킨 주세요,냅킨,티슈,각티슈",
            standardItem = "냅킨",
            promptSpeech = "휴지 갖다드릴까요?",
            completeSpeech = "휴지 바로 가져다 드리겠습니다.",
            unit = "개"
        ),
        LocalVoiceRule(
            category = "비품/식기",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "빨대 주세요,빨대 하나,빨대 좀,스트로우,빨대",
            standardItem = "빨대",
            promptSpeech = "빨대 {qty_text} 갖다드릴까요?",
            completeSpeech = "빨대 {qty_text} 가져다 드리겠습니다.",
            unit = "개"
        ),
        LocalVoiceRule(
            category = "비품/식기",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "앞접시 주세요,앞접시 하나,앞접시 더,작은접시,개인접시,접시 주세요,앞접시",
            standardItem = "앞접시",
            promptSpeech = "앞접시 {qty_text} 갖다드릴까요?",
            completeSpeech = "앞접시 {qty_text} 가져다 드리겠습니다.",
            unit = "개"
        ),
        LocalVoiceRule(
            category = "비품/식기",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "물컵 주세요,종이컵 주세요,물컵,종이컵",
            standardItem = "물컵",
            promptSpeech = "물컵 {qty_text} 갖다드릴까요?",
            completeSpeech = "물컵 {qty_text} 가져다 드리겠습니다.",
            unit = "개"
        ),
        LocalVoiceRule(
            category = "비품/식기",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "소주잔 주세요,소주잔 하나,소주잔 더,소주잔,소주 잔",
            standardItem = "소주잔",
            promptSpeech = "소주잔 {qty_text} 갖다드릴까요?",
            completeSpeech = "소주잔 {qty_text} 가져다 드리겠습니다.",
            unit = "개"
        ),
        LocalVoiceRule(
            category = "비품/식기",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "맥주잔 주세요,맥주잔 하나,맥주잔 더,맥주잔,맥주 잔,유리잔",
            standardItem = "맥주잔",
            promptSpeech = "맥주잔 {qty_text} 갖다드릴까요?",
            completeSpeech = "맥주잔 {qty_text} 가져다 드리겠습니다.",
            unit = "개"
        ),
        LocalVoiceRule(
            category = "비품/식기",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "얼음컵 주세요,얼음컵,얼음잔,얼음 주세요,각얼음,얼음",
            standardItem = "얼음컵",
            promptSpeech = "얼음컵 {qty_text} 갖다드릴까요?",
            completeSpeech = "얼음컵 {qty_text} 시원하게 가져다 드리겠습니다.",
            unit = "개"
        ),
        LocalVoiceRule(
            category = "비품/식기",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "숟가락 주세요,숟가락 하나,숟가락,숟갈,스푼",
            standardItem = "숟가락",
            promptSpeech = "숟가락 {qty_text} 갖다드릴까요?",
            completeSpeech = "숟가락 {qty_text} 가져다 드리겠습니다.",
            unit = "개"
        ),
        LocalVoiceRule(
            category = "비품/식기",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "젓가락 주세요,젓가락 하나,젓가락,젓갈,나무젓가락",
            standardItem = "젓가락",
            promptSpeech = "젓가락 {qty_text} 갖다드릴까요?",
            completeSpeech = "젓가락 {qty_text} 가져다 드리겠습니다.",
            unit = "개"
        ),
        LocalVoiceRule(
            category = "비품/식기",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "수저 주세요,수저세트,수저 하나,숟가락젓가락,수저",
            standardItem = "수저세트",
            promptSpeech = "수저 {qty_text} 갖다드릴까요?",
            completeSpeech = "수저 {qty_text} 가져다 드리겠습니다.",
            unit = "개"
        ),
        LocalVoiceRule(
            category = "비품/식기",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "포크 주세요,포크 하나,아기 포크,어린이포크,포크",
            standardItem = "포크",
            promptSpeech = "포크 {qty_text} 갖다드릴까요?",
            completeSpeech = "포크 {qty_text} 가져다 드리겠습니다.",
            unit = "개"
        ),
        LocalVoiceRule(
            category = "비품/식기",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "가위 주세요,고기가위,가위 바꿔주세요,가위",
            standardItem = "가위",
            promptSpeech = "가위 갖다드릴까요?",
            completeSpeech = "새 가위 바로 가져다 드리겠습니다.",
            unit = "개"
        ),
        LocalVoiceRule(
            category = "비품/식기",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "집게 주세요,고기집게,집게 바꿔주세요,집게",
            standardItem = "집게",
            promptSpeech = "집게 갖다드릴까요?",
            completeSpeech = "새 집게 바로 가져다 드리겠습니다.",
            unit = "개"
        ),
        LocalVoiceRule(
            category = "비품/식기",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "병따개 주세요,오프너 주세요,뚜껑따개,병따개,오프너",
            standardItem = "병따개",
            promptSpeech = "병따개 갖다드릴까요?",
            completeSpeech = "병따개 바로 가져다 드리겠습니다.",
            unit = "개"
        ),
        LocalVoiceRule(
            category = "비품/식기",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "아기의자 주세요,유아의자,베이비체어,어린이의자,아기 의자,아기의자",
            standardItem = "아기의자",
            promptSpeech = "아기의자 가져다드릴까요?",
            completeSpeech = "아기의자 바로 준비해 드리겠습니다.",
            unit = "개"
        ),
        LocalVoiceRule(
            category = "비품/식기",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "이쑤시개 주세요,이쑤시개,치실",
            standardItem = "이쑤시개",
            promptSpeech = "이쑤시개 갖다드릴까요?",
            completeSpeech = "이쑤시개 바로 가져다 드리겠습니다.",
            unit = "개"
        ),

        // =====================================================
        // 7. 반찬 / 채소 / 소스 리필 (CONFIRM) - 16개
        // =====================================================
        LocalVoiceRule(
            category = "반찬/리필",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "상추 더 주세요,상추 리필,상추 좀,상추",
            standardItem = "상추",
            promptSpeech = "상추 더 갖다드릴까요?",
            completeSpeech = "상추 신선하게 더 가져다 드리겠습니다.",
            unit = "접시"
        ),
        LocalVoiceRule(
            category = "반찬/리필",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "깻잎 더 주세요,깻잎 리필,깻잎 좀,깻잎,깨잎",
            standardItem = "깻잎",
            promptSpeech = "깻잎 더 갖다드릴까요?",
            completeSpeech = "깻잎 더 가져다 드리겠습니다.",
            unit = "접시"
        ),
        LocalVoiceRule(
            category = "반찬/리필",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "마늘 더 주세요,마늘 리필,깐마늘,편마늘,마늘 좀,마늘",
            standardItem = "마늘",
            promptSpeech = "마늘 더 갖다드릴까요?",
            completeSpeech = "마늘 더 가져다 드리겠습니다.",
            unit = "접시"
        ),
        LocalVoiceRule(
            category = "반찬/리필",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "고추 더 주세요,고추 리필,청양고추,땡초,풋고추,고추",
            standardItem = "고추",
            promptSpeech = "고추 더 갖다드릴까요?",
            completeSpeech = "고추 더 가져다 드리겠습니다.",
            unit = "접시"
        ),
        LocalVoiceRule(
            category = "반찬/리필",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "쌈장 더 주세요,쌈장 리필,양념장,쌈장",
            standardItem = "쌈장",
            promptSpeech = "쌈장 더 갖다드릴까요?",
            completeSpeech = "쌈장 더 가져다 드리겠습니다.",
            unit = "개"
        ),
        LocalVoiceRule(
            category = "반찬/리필",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "기름장 더 주세요,기름장,소금기름장,참기름장,기름소금",
            standardItem = "기름장",
            promptSpeech = "기름장 더 갖다드릴까요?",
            completeSpeech = "기름장 더 가져다 드리겠습니다.",
            unit = "개"
        ),
        LocalVoiceRule(
            category = "반찬/리필",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "소금 더 주세요,맛소금,소금 좀,소금",
            standardItem = "소금",
            promptSpeech = "소금 더 갖다드릴까요?",
            completeSpeech = "소금 더 가져다 드리겠습니다.",
            unit = "개"
        ),
        LocalVoiceRule(
            category = "반찬/리필",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "와사비 더 주세요,와사비,고추냉이,생와사비",
            standardItem = "와사비",
            promptSpeech = "와사비 더 갖다드릴까요?",
            completeSpeech = "와사비 더 가져다 드리겠습니다.",
            unit = "개"
        ),
        LocalVoiceRule(
            category = "반찬/리필",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "김치 더 주세요,김치 리필,배추김치,익은김치,김치",
            standardItem = "김치",
            promptSpeech = "김치 더 갖다드릴까요?",
            completeSpeech = "김치 더 가져다 드리겠습니다.",
            unit = "접시"
        ),
        LocalVoiceRule(
            category = "반찬/리필",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "콩나물 더 주세요,콩나물무침,콩나물",
            standardItem = "콩나물",
            promptSpeech = "콩나물 더 갖다드릴까요?",
            completeSpeech = "콩나물 더 가져다 드리겠습니다.",
            unit = "접시"
        ),
        LocalVoiceRule(
            category = "반찬/리필",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "파채 더 주세요,파채,파무침,파절이,파겉절이",
            standardItem = "파채",
            promptSpeech = "파채 더 갖다드릴까요?",
            completeSpeech = "파채 더 가져다 드리겠습니다.",
            unit = "접시"
        ),
        LocalVoiceRule(
            category = "반찬/리필",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "양파절임 더 주세요,양파절임,양파소스,양파장아찌,양파",
            standardItem = "양파절임",
            promptSpeech = "양파절임 더 갖다드릴까요?",
            completeSpeech = "양파절임 더 가져다 드리겠습니다.",
            unit = "접시"
        ),
        LocalVoiceRule(
            category = "반찬/리필",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "쌈무 더 주세요,쌈무,무쌈",
            standardItem = "쌈무",
            promptSpeech = "쌈무 더 갖다드릴까요?",
            completeSpeech = "쌈무 더 가져다 드리겠습니다.",
            unit = "접시"
        ),
        LocalVoiceRule(
            category = "반찬/리필",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "멜젓 더 주세요,멜젓,멸치젓",
            standardItem = "멜젓",
            promptSpeech = "멜젓 더 갖다드릴까요?",
            completeSpeech = "멜젓 더 가져다 드리겠습니다.",
            unit = "개"
        ),
        LocalVoiceRule(
            category = "반찬/리필",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "명이나물 더 주세요,명이나물,명이",
            standardItem = "명이나물",
            promptSpeech = "명이나물 더 갖다드릴까요?",
            completeSpeech = "명이나물 더 가져다 드리겠습니다.",
            unit = "접시"
        ),
        LocalVoiceRule(
            category = "반찬/리필",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "반찬 리필해 주세요,반찬 리필,반찬 더 주세요,반찬 좀,밑반찬,기본찬",
            standardItem = "반찬리필",
            promptSpeech = "기본 반찬 리필해 드릴까요?",
            completeSpeech = "기본 반찬 바로 리필해 드리겠습니다.",
            unit = ""
        ),

        // =====================================================
        // 8. 매장 서비스 (CONFIRM) - 13개
        // =====================================================
        LocalVoiceRule(
            category = "서비스",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "불판 갈아주세요,불판 바꿔주세요,불판 교체,불판 갈아줘,판 갈아줘,판 갈아주세요,불판 탔어요,불판",
            standardItem = "불판교체",
            promptSpeech = "불판 갈아드릴까요?",
            completeSpeech = "네, 새 불판으로 바로 갈아드리겠습니다.",
            unit = ""
        ),
        LocalVoiceRule(
            category = "서비스",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "숯불 더 넣어주세요,숯불 추가,숯불 올려주세요,숯 추가,숯 넣어줘,불이 약해요",
            standardItem = "숯불추가",
            promptSpeech = "숯불 더 넣어드릴까요?",
            completeSpeech = "네, 숯불 바로 보충해 드리겠습니다.",
            unit = ""
        ),
        LocalVoiceRule(
            category = "서비스",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "숯불 빼주세요,숯불 빼기,숯 빼줘,불 빼줘,불이 너무 세요",
            standardItem = "숯불빼기",
            promptSpeech = "숯불 좀 빼드릴까요?",
            completeSpeech = "네, 숯불을 조금 빼드리겠습니다.",
            unit = ""
        ),
        LocalVoiceRule(
            category = "서비스",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "불 세게 해주세요,불 올려주세요,불 좀 키워주세요,불 켜주세요,불 세게",
            standardItem = "불 세게",
            promptSpeech = "불을 더 세게 올려드릴까요?",
            completeSpeech = "네, 화력을 높여 드리겠습니다.",
            unit = ""
        ),
        LocalVoiceRule(
            category = "서비스",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "불 약하게 해주세요,불 줄여주세요,불 낮춰주세요,불 약하게",
            standardItem = "불 약하게",
            promptSpeech = "불을 약하게 줄여드릴까요?",
            completeSpeech = "네, 불을 약하게 줄여드리겠습니다.",
            unit = ""
        ),
        LocalVoiceRule(
            category = "서비스",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "고기 잘라주세요,고기 좀 구워주세요,고기 구워주세요,고기 커팅",
            standardItem = "고기커팅",
            promptSpeech = "직원이 고기 구워드릴까요?",
            completeSpeech = "네, 직원이 바로 가서 도와드리겠습니다.",
            unit = ""
        ),
        LocalVoiceRule(
            category = "서비스",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "배기통 내려주세요,배기통 올려주세요,후드 내려줘,환풍기 조절,환풍기,배기통",
            standardItem = "배기통조절",
            promptSpeech = "환풍기 조절해 드릴까요?",
            completeSpeech = "네, 환풍기 확인해 드리겠습니다.",
            unit = ""
        ),
        LocalVoiceRule(
            category = "서비스",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "카드 결제할게요,카드 결제,카드로 할게요,카드로 계산,카드요",
            standardItem = "카드결제",
            promptSpeech = "카드 결제로 도와드릴까요?",
            completeSpeech = "네, 카드 결제 준비해 드리겠습니다.",
            unit = ""
        ),
        LocalVoiceRule(
            category = "서비스",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "현금 결제할게요,현금 결제,현금으로 할게요,현금으로 계산,현금이요",
            standardItem = "현금결제",
            promptSpeech = "현금 결제로 도와드릴까요?",
            completeSpeech = "네, 현금 결제 준비해 드리겠습니다.",
            unit = ""
        ),
        LocalVoiceRule(
            category = "서비스",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "영수증 주세요,영수증 출력해 주세요,현금영수증,매출전표,영수증",
            standardItem = "영수증",
            promptSpeech = "영수증 출력해 드릴까요?",
            completeSpeech = "네, 영수증 바로 준비해 드리겠습니다.",
            unit = ""
        ),
        LocalVoiceRule(
            category = "서비스",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "포장해 주세요,남은 거 포장,포장 용기 주세요,포장요청,포장",
            standardItem = "포장요청",
            promptSpeech = "남은 음식 포장 도와드릴까요?",
            completeSpeech = "네, 포장 용기 준비해 드리겠습니다.",
            unit = ""
        ),
        LocalVoiceRule(
            category = "서비스",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "여기 테이블 좀 닦아주세요,테이블 닦아주세요,상 좀 닦아주세요,행주 주세요",
            standardItem = "테이블정리",
            promptSpeech = "테이블 닦아드릴까요?",
            completeSpeech = "네, 바로 가서 테이블 닦아드리겠습니다.",
            unit = ""
        ),
        LocalVoiceRule(
            category = "서비스",
            actionType = LocalVoiceRule.ACTION_CONFIRM,
            triggerPatterns = "직원 좀 불러주세요,직원호출,여기 좀 봐주세요,이모님,저기요,도와주세요",
            standardItem = "직원호출",
            promptSpeech = "직원을 바로 불러드릴까요?",
            completeSpeech = "네, 직원이 곧 테이블로 가겠습니다.",
            unit = ""
        ),

        // =====================================================
        // 9. 매장 안내 / 즉시 로컬 응답 (DIRECT_REPLY) - 18개
        // =====================================================
        LocalVoiceRule(
            category = "매장안내",
            actionType = LocalVoiceRule.ACTION_DIRECT_REPLY,
            triggerPatterns = "화장실 어디예요,화장실이 어디예요,화장실 위치,화장실 어디",
            standardItem = "",
            promptSpeech = "화장실은 매장 출입구 쪽 복도에 있습니다."
        ),
        LocalVoiceRule(
            category = "매장안내",
            actionType = LocalVoiceRule.ACTION_DIRECT_REPLY,
            triggerPatterns = "와이파이 비밀번호 뭐예요,와이파이 비번,와이파이 되나요,와이파이",
            standardItem = "",
            promptSpeech = "와이파이 비밀번호는 카운터 옆 안내판에 적혀 있습니다."
        ),
        LocalVoiceRule(
            category = "매장안내",
            actionType = LocalVoiceRule.ACTION_DIRECT_REPLY,
            triggerPatterns = "고기 원산지가 어디예요,원산지 어디예요,국내산인가요,수입산인가요,원산지",
            standardItem = "",
            promptSpeech = "저희 매장은 신선한 국내산 돼지고기를 사용하고 있습니다."
        ),
        LocalVoiceRule(
            category = "매장안내",
            actionType = LocalVoiceRule.ACTION_DIRECT_REPLY,
            triggerPatterns = "추천 메뉴 뭐예요,뭐가 맛있어요,제일 잘 나가는 게 뭐예요,인기 메뉴",
            standardItem = "",
            promptSpeech = "가장 인기 있는 메뉴는 숙성 삼겹살과 생목살입니다."
        ),
        LocalVoiceRule(
            category = "매장안내",
            actionType = LocalVoiceRule.ACTION_DIRECT_REPLY,
            triggerPatterns = "몇 시까지 해요,영업시간,문 몇 시에 닫아요,마감 시간",
            standardItem = "",
            promptSpeech = "저희 매장은 밤 11시까지 영업합니다."
        ),
        LocalVoiceRule(
            category = "매장안내",
            actionType = LocalVoiceRule.ACTION_DIRECT_REPLY,
            triggerPatterns = "주차 되나요,주차장 어디예요,주차 확인,주차권",
            standardItem = "",
            promptSpeech = "주차 등록은 계산하실 때 카운터에서 도와드립니다."
        ),
        LocalVoiceRule(
            category = "매장안내",
            actionType = LocalVoiceRule.ACTION_DIRECT_REPLY,
            triggerPatterns = "많이 맵나요,매워요,안 맵나요,아이도 먹을 수 있나요",
            standardItem = "",
            promptSpeech = "비빔냉면과 김치찌개는 약간 매콤하고, 계란찜과 공기밥은 순하게 드실 수 있습니다."
        ),
        LocalVoiceRule(
            category = "매장안내",
            actionType = LocalVoiceRule.ACTION_DIRECT_REPLY,
            triggerPatterns = "셀프바 어디예요,반찬 어디 있어요,야채 더 어디서 가져와요,셀프바",
            standardItem = "",
            promptSpeech = "셀프바는 매장 중앙에 있으며, 말씀해 주시면 자리로도 가져다 드립니다."
        ),
        LocalVoiceRule(
            category = "매장안내",
            actionType = LocalVoiceRule.ACTION_DIRECT_REPLY,
            triggerPatterns = "충전기 있어요,핸드폰 충전 되나요,폰 충전기,충전기",
            standardItem = "",
            promptSpeech = "휴대폰 충전기는 카운터에 말씀해 주시면 대여해 드립니다."
        ),
        LocalVoiceRule(
            category = "매장안내",
            actionType = LocalVoiceRule.ACTION_DIRECT_REPLY,
            triggerPatterns = "메뉴판 주세요,메뉴 뭐 있어요,가격표 어디 있어요,메뉴판",
            standardItem = "",
            promptSpeech = "메뉴판은 테이블 옆 거치대 또는 벽면 차림표를 참고해 주세요."
        ),
        LocalVoiceRule(
            category = "매장안내",
            actionType = LocalVoiceRule.ACTION_DIRECT_REPLY,
            triggerPatterns = "고기 1인분 몇 그램이에요,몇 그램이에요,양이 얼마나 돼요",
            standardItem = "",
            promptSpeech = "고기 1인분 기준 중량은 180그램입니다."
        ),
        LocalVoiceRule(
            category = "매장안내",
            actionType = LocalVoiceRule.ACTION_DIRECT_REPLY,
            triggerPatterns = "에어컨 좀 켜주세요,더워요,좀 덥네요,에어컨 좀 낮춰주세요",
            standardItem = "",
            promptSpeech = "실내 온도를 시원하게 조절해 드리겠습니다."
        ),
        LocalVoiceRule(
            category = "매장안내",
            actionType = LocalVoiceRule.ACTION_DIRECT_REPLY,
            triggerPatterns = "추워요,좀 춥네요,에어컨 좀 줄여주세요,에어컨 꺼주세요",
            standardItem = "",
            promptSpeech = "실내 온도를 따뜻하게 조절해 드리겠습니다."
        ),
        LocalVoiceRule(
            category = "매장안내",
            actionType = LocalVoiceRule.ACTION_DIRECT_REPLY,
            triggerPatterns = "결제 방법 뭐 돼요,삼성페이 되나요,애플페이 되나요,계좌이체 되나요",
            standardItem = "",
            promptSpeech = "카드, 현금, 삼성페이 모두 결제 가능합니다."
        ),
        LocalVoiceRule(
            category = "매장안내",
            actionType = LocalVoiceRule.ACTION_DIRECT_REPLY,
            triggerPatterns = "안녕하세요,반가워요,수고하세요",
            standardItem = "",
            promptSpeech = "안녕하세요, 반갑습니다. 필요한 게 있으시면 언제든 말씀해 주세요."
        ),
        LocalVoiceRule(
            category = "매장안내",
            actionType = LocalVoiceRule.ACTION_DIRECT_REPLY,
            triggerPatterns = "감사합니다,고마워요,고맙습니다,수고해요",
            standardItem = "",
            promptSpeech = "감사합니다. 맛있게 식사하세요!"
        ),
        LocalVoiceRule(
            category = "매장안내",
            actionType = LocalVoiceRule.ACTION_DIRECT_REPLY,
            triggerPatterns = "너무 맛있어요,맛있네요,고기 좋네요,최고예요",
            standardItem = "",
            promptSpeech = "맛있게 드셔주셔서 감사합니다!"
        ),
        LocalVoiceRule(
            category = "매장안내",
            actionType = LocalVoiceRule.ACTION_DIRECT_REPLY,
            triggerPatterns = "내 말 들려요,잘 들려요,테스트,목소리 들리나요",
            standardItem = "",
            promptSpeech = "네, 잘 들립니다. 원하시는 내용을 말씀해 주세요."
        )
    )
}
