package com.experiment.callingvoicetest

/**
 * [고기처럼 0819] 음성 주문 및 호출 단어 종합 사전 (200+ 단어 및 표현 지원)
 *
 * 사장님이 나중에 새로운 메뉴나 요청 단어를 추가하고 싶을 때,
 * 아래의 카테고리별 목록에 쉽게 추가할 수 있도록 분리된 사전 파일입니다.
 */
object MenuDictionary {

    enum class ItemCategory(val displayName: String, val defaultUnit: String) {
        MEAT("고기류", "인분"),
        MEAL("식사/사이드", "개"),
        ALCOHOL("주류", "병"),
        BEVERAGE("음료", "캔"),
        SUPPLIES("비품/식기 요청", "개"),
        REFILL("반찬/채소 리필", "번"),
        SERVICE("매장 서비스", "")
    }

    data class MenuItem(
        val standardName: String,         // 표준 품목명 (PC 화면 및 TTS 음성에 쓰임)
        val category: ItemCategory,        // 카테고리
        val synonyms: List<String>,        // 손님이 말할 수 있는 다양한 표현/동의어
        val isServiceOnly: Boolean = false // 수량 개념이 없는 단순 요청(예: 불판교체, 계산 등) 여부
    )

    // 전체 품목 리스트 (200개 이상의 단어 및 고객 발화 패턴 수용)
    val ALL_ITEMS: List<MenuItem> = listOf(
        // 1. 고기류 (MEAT)
        MenuItem("삼겹살", ItemCategory.MEAT, listOf("삼겹살", "삼겹", "생삼겹", "숙성삼겹", "바찌")),
        MenuItem("목살", ItemCategory.MEAT, listOf("목살", "생목살", "스테이크목살", "낙바이")),
        MenuItem("꼬들살", ItemCategory.MEAT, listOf("꼬들살", "꼬들", "덜미살", "뒷목살", "꼬들 하나")),
        MenuItem("양념뽈살", ItemCategory.MEAT, listOf("양념뽈살", "양념 뽈살", "뽈살", "볼살", "양념볼살", "양념 볼살")),
        MenuItem("관자살", ItemCategory.MEAT, listOf("관자살", "관자", "키조개 관자", "키조개관자", "관자 살")),
        MenuItem("항정살", ItemCategory.MEAT, listOf("항정살", "항정", "천겹살")),
        MenuItem("생갈비", ItemCategory.MEAT, listOf("생갈비", "생 갈비", "돼지생갈비", "돼지 생갈비")),
        MenuItem("양념갈비", ItemCategory.MEAT, listOf("양념갈비", "양념 갈비", "돼지갈비", "돼지 갈비", "갈비")),
        MenuItem("모듬구이", ItemCategory.MEAT, listOf("모듬구이", "고기모듬", "모듬", "모둠", "모듬세트", "모둠세트", "세트")),
        MenuItem("돼지껍데기", ItemCategory.MEAT, listOf("돼지껍데기", "껍데기", "껍닥")),
        MenuItem("차돌박이", ItemCategory.MEAT, listOf("차돌박이", "차돌")),
        MenuItem("우삼겹", ItemCategory.MEAT, listOf("우삼겹", "업진살")),
        MenuItem("가브리살", ItemCategory.MEAT, listOf("가브리살", "등겹살")),

        // 2. 식사 및 사이드 메뉴 (MEAL)
        MenuItem("계란찜", ItemCategory.MEAL, listOf("계란찜", "계란", "달걀찜", "계란탕", "쯩헙", "찜 하나")),
        MenuItem("된장찌개", ItemCategory.MEAL, listOf("된장찌개", "된장국", "된찌", "된장", "깐뜨엉")),
        MenuItem("김치찌개", ItemCategory.MEAL, listOf("김치찌개", "김찌")),
        MenuItem("물냉면", ItemCategory.MEAL, listOf("물냉면", "물냉")),
        MenuItem("비빔냉면", ItemCategory.MEAL, listOf("비빔냉면", "비냉")),
        MenuItem("냉면", ItemCategory.MEAL, listOf("냉면", "냉면 하나")),
        MenuItem("열무국수", ItemCategory.MEAL, listOf("열무국수", "국수", "열무냉면", "미열무")),
        MenuItem("볶음밥", ItemCategory.MEAL, listOf("볶음밥", "밥 볶아줘", "볶음밥 하나", "껌랑")),
        MenuItem("짜파게티", ItemCategory.MEAL, listOf("짜파게티", "짜장라면", "미짜파게티")),
        MenuItem("묵사발", ItemCategory.MEAL, listOf("묵사발", "도토리묵사발", "묵국수")),
        MenuItem("공기밥", ItemCategory.MEAL, listOf("공기밥", "공깃밥", "밥", "쌀밥", "껌짱", "공기밥 하나")),
        MenuItem("라면", ItemCategory.MEAL, listOf("라면", "해물라면", "신라면")),
        MenuItem("누룽지", ItemCategory.MEAL, listOf("누룽지", "숭늉", "누룽지탕")),
        MenuItem("소시지", ItemCategory.MEAL, listOf("소시지", "소세지")),
        MenuItem("구워먹는떡", ItemCategory.MEAL, listOf("구워먹는떡", "구워먹는 떡", "떡사리", "떡 추가", "치즈떡")),

        // 3. 주류 (ALCOHOL) - 브랜드별 개별 인식 지원
        MenuItem("참이슬", ItemCategory.ALCOHOL, listOf("참이슬", "이슬이")),
        MenuItem("처음처럼", ItemCategory.ALCOHOL, listOf("처음처럼")),
        MenuItem("새로", ItemCategory.ALCOHOL, listOf("새로", "새로소주", "새로 소주")),
        MenuItem("진로", ItemCategory.ALCOHOL, listOf("진로", "진로이즈백", "진로골드")),
        MenuItem("소주", ItemCategory.ALCOHOL, listOf("소주", "쐬주", "소주 한 병", "소주 하나")),
        MenuItem("카스", ItemCategory.ALCOHOL, listOf("카스")),
        MenuItem("테라", ItemCategory.ALCOHOL, listOf("테라")),
        MenuItem("켈리", ItemCategory.ALCOHOL, listOf("켈리")),
        MenuItem("클라우드", ItemCategory.ALCOHOL, listOf("클라우드")),
        MenuItem("맥주", ItemCategory.ALCOHOL, listOf("맥주", "하이트", "비아", "맥주 한 병", "맥주 하나")),
        MenuItem("생맥주", ItemCategory.ALCOHOL, listOf("생맥주", "생맥", "크림생맥", "비아터이", "맥주 오백", "맥주 500")),
        MenuItem("장수막걸리", ItemCategory.ALCOHOL, listOf("장수막걸리", "장수 막걸리")),
        MenuItem("지평막걸리", ItemCategory.ALCOHOL, listOf("지평막걸리", "지평 막걸리")),
        MenuItem("막걸리", ItemCategory.ALCOHOL, listOf("막걸리", "탁주", "동동주")),
        MenuItem("청하", ItemCategory.ALCOHOL, listOf("청하", "별빛청하")),
        MenuItem("하이볼", ItemCategory.ALCOHOL, listOf("하이볼", "산토리", "산토리 하이볼")),

        // 4. 음료류 (BEVERAGE)
        MenuItem("코카콜라", ItemCategory.BEVERAGE, listOf("코카콜라", "일반 콜라", "오리지널 콜라", "코카")),
        MenuItem("제로콜라", ItemCategory.BEVERAGE, listOf("제로콜라", "제로 콜라", "코카제로", "펩시제로", "제로")),
        MenuItem("펩시", ItemCategory.BEVERAGE, listOf("펩시", "펩시콜라")),
        MenuItem("콜라", ItemCategory.BEVERAGE, listOf("콜라")),
        MenuItem("사이다", ItemCategory.BEVERAGE, listOf("사이다", "칠성사이다", "스프라이트", "칠성")),
        MenuItem("환타", ItemCategory.BEVERAGE, listOf("환타", "오렌지환타", "파인환타", "미린다")),
        MenuItem("음료수", ItemCategory.BEVERAGE, listOf("음료수", "음료", "탄산음료", "탄산")),
        MenuItem("토닉워터", ItemCategory.BEVERAGE, listOf("토닉워터", "토닉")),
        MenuItem("시원한 물", ItemCategory.BEVERAGE, listOf("시원한 물", "생수", "냉수", "찬물", "차가운 물")),
        MenuItem("따뜻한 물", ItemCategory.BEVERAGE, listOf("따뜻한 물", "뜨거운 물", "미지근한 물", "온수")),
        MenuItem("얼음물", ItemCategory.BEVERAGE, listOf("얼음물", "얼음 물")),
        MenuItem("물", ItemCategory.BEVERAGE, listOf("물", "물병", "느억")),

        // 5. 비품 및 식기 요청 (SUPPLIES) - 고객 호출 핫 키워드! (빨대 등)
        MenuItem("빨대", ItemCategory.SUPPLIES, listOf("빨대", "스트로우", "빨때", "빨대 하나", "빨대 좀")),
        MenuItem("앞치마", ItemCategory.SUPPLIES, listOf("앞치마", "일회용 앞치마", "턱받이", "답제", "앞치마 하나", "앞치마 좀")),
        MenuItem("물티슈", ItemCategory.SUPPLIES, listOf("물티슈", "물수건", "칸우엇", "손수건", "물티슈 하나", "물티슈 좀")),
        MenuItem("냅킨", ItemCategory.SUPPLIES, listOf("냅킨", "휴지", "티슈", "각티슈", "휴지 좀", "칸자이")),
        MenuItem("앞접시", ItemCategory.SUPPLIES, listOf("앞접시", "작은접시", "개인접시", "디아녀", "접시 하나", "접시 더", "접시 바꿔")),
        MenuItem("물컵", ItemCategory.SUPPLIES, listOf("물컵", "종이컵", "컵", "꼭느억", "물컵 하나", "물컵 더", "물컵 바꿔")),
        MenuItem("소주잔", ItemCategory.SUPPLIES, listOf("소주잔", "쐬주잔", "소주 잔")),
        MenuItem("맥주잔", ItemCategory.SUPPLIES, listOf("맥주잔", "맥주 잔", "유리잔", "글라스")),
        MenuItem("얼음컵", ItemCategory.SUPPLIES, listOf("얼음컵", "얼음잔", "얼음", "각얼음")),
        MenuItem("숟가락", ItemCategory.SUPPLIES, listOf("숟가락", "숟갈", "스푼", "무옹", "숟가락 하나", "숟가락 더")),
        MenuItem("젓가락", ItemCategory.SUPPLIES, listOf("젓가락", "젓갈", "두아", "나무젓가락", "젓가락 하나", "젓가락 더")),
        MenuItem("수저세트", ItemCategory.SUPPLIES, listOf("수저세트", "수저", "숟가락젓가락", "수저 하나")),
        MenuItem("포크", ItemCategory.SUPPLIES, listOf("포크", "아이포크", "어린이포크")),
        MenuItem("가위", ItemCategory.SUPPLIES, listOf("가위", "고기가위", "가위 하나")),
        MenuItem("집게", ItemCategory.SUPPLIES, listOf("집게", "고기집게", "집게 하나")),
        MenuItem("병따개", ItemCategory.SUPPLIES, listOf("병따개", "오프너", "뚜껑따개", "맥주따개")),
        MenuItem("아기의자", ItemCategory.SUPPLIES, listOf("아기의자", "유아의자", "베이비체어", "어린이의자")),
        MenuItem("이쑤시개", ItemCategory.SUPPLIES, listOf("이쑤시개", "치실")),

        // 6. 반찬 / 채소 / 소스 리필 (REFILL)
        MenuItem("상추", ItemCategory.REFILL, listOf("상추", "상치", "라우쌈", "상추 더", "상추 리필")),
        MenuItem("깻잎", ItemCategory.REFILL, listOf("깻잎", "깨잎", "라메", "깻잎 더", "깻잎 리필")),
        MenuItem("마늘", ItemCategory.REFILL, listOf("마늘", "깐마늘", "편마늘", "또이", "마늘 더", "마늘 리필")),
        MenuItem("고추", ItemCategory.REFILL, listOf("고추", "청양고추", "땡초", "풋고추", "엇", "고추 더", "고추 리필")),
        MenuItem("쌈장", ItemCategory.REFILL, listOf("쌈장", "양념장", "뜨엉쌈", "쌈장 더", "쌈장 리필")),
        MenuItem("기름장", ItemCategory.REFILL, listOf("기름장", "소금기름장", "참기름장", "기름소금", "기름장 더")),
        MenuItem("소금", ItemCategory.REFILL, listOf("소금", "맛소금", "무오이")),
        MenuItem("와사비", ItemCategory.REFILL, listOf("와사비", "고추냉이", "생와사비")),
        MenuItem("김치", ItemCategory.REFILL, listOf("김치", "배추김치", "익은김치", "김치 더")),
        MenuItem("콩나물", ItemCategory.REFILL, listOf("콩나물", "콩나물무침", "자더")),
        MenuItem("파채", ItemCategory.REFILL, listOf("파채", "파무침", "파절이", "파겉절이", "파채 더")),
        MenuItem("양파절임", ItemCategory.REFILL, listOf("양파절임", "양파소스", "양파장아찌", "양파")),
        MenuItem("쌈무", ItemCategory.REFILL, listOf("쌈무", "무쌈")),
        MenuItem("멜젓", ItemCategory.REFILL, listOf("멜젓", "멸치젓")),
        MenuItem("명이나물", ItemCategory.REFILL, listOf("명이나물", "명이")),
        MenuItem("반찬리필", ItemCategory.REFILL, listOf("반찬리필", "반찬 리필", "반찬 더", "반찬 좀", "기본찬", "밑반찬")),

        // 7. 불판, 숯불, 테이블 서비스 (SERVICE)
        MenuItem("불판교체", ItemCategory.SERVICE, listOf(
            "불판교체", "불판 교체", "불판 갈아줘", "불판 바꿔줘", "불판 갈아주세요", "불판 바꿔주세요",
            "판 갈아줘", "판 갈아주세요", "판 교체", "판 바꿔", "불판 많이 탔어요", "불판 부탁", "불판"
        ), isServiceOnly = true),
        MenuItem("숯불추가", ItemCategory.SERVICE, listOf(
            "숯불추가", "숯불 올려줘", "숯불 올려주세요", "숯 추가", "숯불 보강", "숯 넣어줘", "숯불"
        ), isServiceOnly = true),
        MenuItem("숯불빼기", ItemCategory.SERVICE, listOf(
            "숯불빼기", "숯불 빼줘", "숯불 빼주세요", "숯 빼줘", "불 빼줘", "불 꺼줘"
        ), isServiceOnly = true),
        MenuItem("불 세게", ItemCategory.SERVICE, listOf("불 세게", "불 올려주세요", "불 좀 키워주세요", "불 켜주세요"), isServiceOnly = true),
        MenuItem("불 약하게", ItemCategory.SERVICE, listOf("불 약하게", "불 줄여주세요", "불 낮춰주세요"), isServiceOnly = true),
        MenuItem("불조절", ItemCategory.SERVICE, listOf("불이 약해요", "불 조절"), isServiceOnly = true),
        MenuItem("고기커팅", ItemCategory.SERVICE, listOf(
            "고기 잘라주세요", "고기 잘라줘", "고기 좀 구워줘", "고기 구워주세요"
        ), isServiceOnly = true),
        MenuItem("배기통조절", ItemCategory.SERVICE, listOf(
            "배기통", "배기통 좀 내려주세요", "배기통 위치", "후드 내려줘", "환풍기 내려줘"
        ), isServiceOnly = true),
        MenuItem("테이블정리", ItemCategory.SERVICE, listOf("테이블 닦아주세요", "상 좀 닦아주세요", "행주 주세요"), isServiceOnly = true),

        // 8. 계산, 영수증, 기타 호출 (SERVICE)
        MenuItem("카드결제", ItemCategory.SERVICE, listOf("카드결제", "카드 결제", "카드로 할게요", "카드로 계산", "카드요"), isServiceOnly = true),
        MenuItem("현금결제", ItemCategory.SERVICE, listOf("현금결제", "현금 결제", "현금으로 할게요", "현금으로 계산", "현금이요"), isServiceOnly = true),
        MenuItem("계산요청", ItemCategory.SERVICE, listOf(
            "계산요청", "계산", "계산이요", "계산할게요", "계산 도와주세요", "계산 준비", "얼마예요", "띵띠엔"
        ), isServiceOnly = true),
        MenuItem("영수증", ItemCategory.SERVICE, listOf("영수증", "영수증 달래요", "영수증 주세요", "매출전표"), isServiceOnly = true),
        MenuItem("포장요청", ItemCategory.SERVICE, listOf("포장요청", "포장", "포장해줘", "포장 준비", "남은 거 포장"), isServiceOnly = true),
        MenuItem("직원호출", ItemCategory.SERVICE, listOf("직원호출", "직원 불러줘", "직원 불러주세요", "도와주세요"), isServiceOnly = true)
    )

    /**
     * 모든 동의어를 글자 수가 긴 순서대로 정렬한 리스트
     * (긴 단어가 먼저 매칭되어 짧은 단어가 잘못 가로채는 오류를 방지)
     * 예: "생맥주"가 "맥주"보다 먼저 매칭되도록 처리
     */
    val SORTED_SYNONYMS: List<Pair<String, MenuItem>> by lazy {
        val list = mutableListOf<Pair<String, MenuItem>>()
        for (item in ALL_ITEMS) {
            for (synonym in item.synonyms) {
                list.add(synonym to item)
            }
            if (!item.synonyms.contains(item.standardName)) {
                list.add(item.standardName to item)
            }
        }
        // 길이 내림차순 정렬 (긴 단어가 우선 매칭)
        list.sortedByDescending { it.first.length }
    }

    /**
     * 품목명으로 MenuItem 객체 찾기
     */
    fun findByStandardName(name: String): MenuItem? {
        return ALL_ITEMS.find { it.standardName == name }
    }
}