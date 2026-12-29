package inc.`fun`.joyride.skydive

import android.text.InputType
import android.view.accessibility.AccessibilityWindowInfo
import org.junit.Assert.*
import org.junit.Test

class HandsTest {
    private fun window(
        id: Int = 7,
        type: Int = AccessibilityWindowInfo.TYPE_APPLICATION,
        layer: Int = 1,
        active: Boolean = id == 7,
        focused: Boolean = active,
        visible: Boolean = true,
    ) = Hands.WindowMark(id, type, layer, active, focused, visible, null)

    private val app = window()
    private val ime = window(8, AccessibilityWindowInfo.TYPE_INPUT_METHOD, 2)
    private fun snapshot(vararg windows: Hands.WindowMark, version: Int = 1) =
        Hands.WindowSnapshot(version, 7, windows.toList())

    @Test fun aNonfocusedInputMethodShowsOnAStableScreenAndHiddenNeedsACompleteOne() {
        val shown = snapshot(ime, app)
        val hidden = snapshot(app)
        assertEquals(KeyboardState.SHOWN, shown.keyboard(false, snapshot(ime, app), 1))
        assertEquals(KeyboardState.HIDDEN, hidden.keyboard(false, snapshot(app), 1))
        assertEquals(KeyboardState.SHOWN, shown.keyboard(true, shown, 1))
        assertEquals(KeyboardState.UNKNOWN, hidden.keyboard(true, hidden, 1))
        // The front window is missing, but the input method is there.
        assertEquals(KeyboardState.SHOWN, snapshot(ime).keyboard(false, snapshot(ime), 1))
        for (invalid in listOf(
            snapshot(), snapshot(app, app), snapshot(window(active = false)),
            snapshot(window(visible = false)), snapshot(window(-1), app), snapshot(window(8, 0), app),
            snapshot(window(layer = -1)), snapshot(window(8, active = true), app),
            snapshot(window(8, focused = true), app),
            snapshot(window(8, AccessibilityWindowInfo.TYPE_INPUT_METHOD, visible = false), app),
        )) assertEquals(KeyboardState.UNKNOWN, invalid.keyboard(false, invalid, 1))
    }

    @Test fun systemWindowsOfUnknownTypeDoNotMakeTheListIncomplete() {
        val overlay = window(1, AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY, 5)
        val left = window(2, -1, 4)
        val right = window(3, -1, 3)
        val shown = snapshot(overlay, left, right, ime, app)
        val hidden = snapshot(overlay, left, right, app)
        assertEquals(KeyboardState.SHOWN, shown.keyboard(false, shown, 1))
        assertEquals(KeyboardState.HIDDEN, hidden.keyboard(false, hidden, 1))
    }

    @Test fun aChangeAcrossThePictureCannotBeMistakenForAShownOrHiddenKeyboard() {
        val shown = snapshot(ime, app)
        val hidden = snapshot(app)
        assertEquals(KeyboardState.UNKNOWN, hidden.keyboard(false, shown, 1))
        for (after in listOf(
            hidden, snapshot(), snapshot(ime), snapshot(ime, window(focused = false)),
            snapshot(window(9, AccessibilityWindowInfo.TYPE_INPUT_METHOD, 2), app),
            snapshot(window(8, AccessibilityWindowInfo.TYPE_INPUT_METHOD, 3), app),
            snapshot(ime, app, version = 2),
        )) assertEquals(KeyboardState.UNKNOWN, shown.keyboard(false, after, 1))
        // The IME disappeared and returned between queries, leaving identical window entries.
        assertEquals(KeyboardState.UNKNOWN, shown.keyboard(false, shown, 3))
    }

    @Test fun dismissBackRequiresTheSameFocusedAppAndAStillVisibleKeyboard() {
        val shown = snapshot(ime, app)
        assertTrue(shown.canDismiss(KeyboardState.SHOWN, false, snapshot(ime, app), 1))
        assertTrue(shown.canDismiss(KeyboardState.SHOWN, true, snapshot(ime, app), 1))
        for (prior in listOf(KeyboardState.HIDDEN, KeyboardState.UNKNOWN))
            assertFalse(shown.canDismiss(prior, false, shown, 1))
        for (live in listOf(snapshot(), snapshot(app), snapshot(ime), snapshot(ime, window(focused = false))))
            assertFalse(shown.canDismiss(KeyboardState.SHOWN, false, live, 1))
        // The keyboard can have gone before both live queries, even though the original look showed it.
        val hidden = snapshot(app)
        assertFalse(hidden.canDismiss(KeyboardState.SHOWN, false, hidden, 1))
        val unfocused = snapshot(ime, window(focused = false))
        assertFalse(unfocused.canDismiss(KeyboardState.SHOWN, false, unfocused, 1))
        assertFalse(shown.canDismiss(KeyboardState.SHOWN, false, shown, 2))
    }

    @Test fun unknownKeyboardRereadsUpToThreeTimesWhenTheWindowListChanges() {
        val shown = snapshot(ime, app)
        val hidden = snapshot(app)
        val versionChanged = Hands.KeyboardRereads()
        assertFalse(versionChanged.next(KeyboardState.SHOWN, shown, hidden, 2))
        assertFalse(versionChanged.next(KeyboardState.HIDDEN, shown, hidden, 2))
        repeat(3) { assertTrue(versionChanged.next(KeyboardState.UNKNOWN, shown, shown, 2)) }
        assertFalse(versionChanged.next(KeyboardState.UNKNOWN, shown, shown, 2))

        val pictureChanged = Hands.KeyboardRereads()
        repeat(3) { assertTrue(pictureChanged.next(KeyboardState.UNKNOWN, hidden, shown, 1)) }
        assertFalse(pictureChanged.next(KeyboardState.UNKNOWN, hidden, shown, 1))
    }

    @Test fun unknownKeyboardKeepsASingleRereadWhenTheWindowListDidNotChange() {
        val shown = snapshot(ime, app)
        val hidden = snapshot(app)
        val stable = Hands.KeyboardRereads()
        assertTrue(stable.next(KeyboardState.UNKNOWN, hidden, hidden, 1))
        assertFalse(stable.next(KeyboardState.UNKNOWN, hidden, hidden, 1))

        val mixed = Hands.KeyboardRereads()
        assertTrue(mixed.next(KeyboardState.UNKNOWN, hidden, hidden, 1))
        assertTrue(mixed.next(KeyboardState.UNKNOWN, hidden, shown, 1))
        assertTrue(mixed.next(KeyboardState.UNKNOWN, shown, shown, 2))
        assertFalse(mixed.next(KeyboardState.UNKNOWN, shown, shown, 2))

        val capped = Hands.KeyboardRereads()
        repeat(3) { assertTrue(capped.next(KeyboardState.UNKNOWN, hidden, shown, 1)) }
        assertFalse(capped.next(KeyboardState.UNKNOWN, hidden, hidden, 1))

        val settled = Hands.KeyboardRereads()
        assertTrue(settled.next(KeyboardState.UNKNOWN, hidden, shown, 1))
        assertTrue(settled.next(KeyboardState.UNKNOWN, hidden, hidden, 1))
        assertFalse(settled.next(KeyboardState.UNKNOWN, hidden, hidden, 1))
    }

    @Test fun onlyAnEditableNonprivateTextUriGetsUriMetadata() {
        val uri = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        assertTrue(Hands.uriInput(true, false, uri))
        assertTrue(Hands.uriInput(true, false, uri or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS))
        assertFalse(Hands.uriInput(false, false, uri))
        assertFalse(Hands.uriInput(true, true, uri))
        for (type in listOf(
            InputType.TYPE_NULL, InputType.TYPE_CLASS_TEXT, InputType.TYPE_TEXT_VARIATION_URI,
            InputType.TYPE_CLASS_NUMBER or InputType.TYPE_TEXT_VARIATION_URI,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
        )) assertFalse(Hands.uriInput(true, false, type))
    }

    private val width = 100
    private fun screen(paint: (Int, Int) -> Int) = ByteArray(width * 200) { paint(it % width, it / width).toByte() }

    @Test fun aPointCountsAsMovedOnlyWhenSomethingElseIsThere() {
        // Rows of a list, each of its own brightness, above a map that never stands still.
        val before = screen { x, y -> if (y < 100) y / 20 * 40 + 20 else (x * 7 + y * 13) % 256 }
        val map = screen { x, y -> if (y < 100) y / 20 * 40 + 20 else (x * 11 + y * 5 + 90) % 256 }
        val scrolled = screen { x, y -> if (y < 100) (y + 20) / 20 * 40 + 20 else (x * 7 + y * 13) % 256 }
        assertFalse(Hands.moved(before, map, width, 50, 50, 12))
        assertTrue(Hands.moved(before, map, width, 50, 150, 12))
        assertTrue(Hands.moved(before, scrolled, width, 50, 50, 12))
        // At the edges of the screen, too.
        assertFalse(Hands.moved(before, before, width, 0, 199, 12))
        assertFalse(Hands.moved(before, map, width, 99, 0, 12))
    }

    @Test fun aListOfTextCountsAsMovedWhenAnotherRowIsThere() {
        // Rows of 20 with a few strokes on the left and nothing else: most of what is there is empty.
        fun list(from: Int) = screen { x, y -> if (x in 5..34 && y % 20 in 7..13 && (x * 31 + (y / 20 + from) * 17 + y % 20 * 5) % 7 < 3) 30 else 250 }
        for (x in listOf(15, 50, 90)) {
            assertTrue("$x", Hands.moved(list(0), list(1), width, x, 70, 12))
            assertFalse("$x", Hands.moved(list(0), list(0), width, x, 70, 12))
        }
    }

    @Test fun onlyTheTimeInALabelMayGoOn() {
        for ((before, after) in listOf("재생 1:23 / 4:56" to "재생 1:25 / 4:56", "광고 · 5초 후 건너뛰기" to "광고 · 3초 후 건너뛰기", "1:59" to "2:00", "146 · 3분 후" to "146 · 2분 후", "OK" to "OK"))
            assertTrue("$before $after", Hands.ticked(before, after, 2000))
        for ((before, after) in listOf("146 · 3분 후" to "341 · 5분 후", "146 · 3분 후" to "146 · 9분 후", "14:00" to "15:00", "14:00" to "14:10", "1" to "2", "101호" to "102호", "1:23" to "다음 1:23", "5초" to "50초"))
            assertFalse("$before $after", Hands.ticked(before, after, 2000))
        assertTrue(Hands.renumbered("나침반. 방위 5도", "나침반. 방위 17도"))
        for ((before, after) in listOf("1" to "7", "나침반. 방위 5도" to "축척 5도")) assertFalse(Hands.renumbered(before, after))
    }

    @Test fun onlyPlausibleElapsedTimeCanChangeBesideAnUnnamedButton() {
        for ((old, now) in listOf("00:12" to "00:13", "5초 후" to "4초 후", "녹음 0:59" to "녹음 1:00"))
            assertTrue(old, Hands.sameContext(old, now, 1000))
        for ((old, now) in listOf("50%" to "51%", "2" to "3", "서울 00:12" to "부산 00:13", "00:12" to "00:27", "2호 3초" to "3호 2초", "0" to "00:00"))
            assertFalse(old, Hands.sameContext(old, now, 1000))
    }

    @Test fun actionsStayProtectedEvenWithoutAPriceOrWhenSplitAcrossChildren() {
        for (name in listOf("지금 지불", "보내", "예약하기", "바로 사기", "밀어서 확인", "Slide to confirm", "예약 · 하 · 기", "지금 · 사 · 기", "지금 납부"))
            assertEquals(name, Hands.OWNER, Hands.whose(name))
        for (name in listOf("전송", "결제", "구매", "주문하기", "지불", "삭제", "동의", "보내기", "송금", "이체")) {
            for (separator in listOf(" · ", " ", "\u200b", "·")) {
                val split = name.toList().joinToString(separator)
                assertEquals(split, Hands.OWNER, Hands.whose(split))
            }
        }
        assertNotEquals(Hands.JOY, Hands.whose("선물 사기"))
        for (label in listOf("결 · 제하기", "보 · 내기", "전 송하세요", "구 · 매하기", "전 · 송", "S · e · n · d"))
            assertEquals(label, Hands.OWNER, Hands.whose(label))
        for (action in listOf("결 재", "결 · 재", "결 · 재하기", "쿠폰 · 사 · 기")) {
            assertNotEquals(action, Hands.JOY, Hands.whose(action))
            assertEquals(action, Hands.OWNER, Hands.whose("$action · 3,000원"))
        }
        for (label in listOf("쿠폰 2장 · 사 · 기", "쿠폰 한 · 개 · 사 · 기", "1매 사 기"))
            assertEquals(label, Hands.ASK, Hands.whose(label))
        for (label in listOf("3,000원 · 사 · 기", "3,000 · 원 · 사 · 기", "상품 3,000원 사 기"))
            assertEquals(label, Hands.OWNER, Hands.whose(label))
        for (word in listOf("Buy", "Send", "Pay", "Order", "Delete", "Allow", "Accept", "Transfer", "Checkout", "Logout", "Signout")) {
            val split = word.toList().joinToString(" · ")
            for (label in listOf("Coupon 2x · $split", "Size M · $split", "2x · $split · L", "$split · 3x")) {
                assertEquals(label, Hands.OWNER, Hands.whose(label))
                assertTrue(label, Hands.protectedAction(label))
            }
        }
        for (label in listOf("S · end", "Ch · eckout", "Sub\u00adscribe", "Sub\u200dscribe", "Sub\ufeffscribe", "Log\u2060out", "로그\u200b아웃", "Pay\u00ad now")) {
            assertEquals(label, Hands.OWNER, Hands.whose(label))
            assertTrue(label, Hands.protectedAction(label))
        }
    }

    @Test fun actionSyllablesCannotBridgeTheBoundaryBetweenOrdinaryWords() {
        for (label in listOf("아동 의류", "운동 의류", "가구 매장", "광주 문화센터", "제주 문화", "정보 내용", "가게 시간", "국제 출발", "최신 청바지")) {
            assertEquals(label, Hands.JOY, Hands.whose(label))
            assertEquals(label, Hands.JOY, Hands.whose(label.replace(" ", " · ")))
        }
        for (label in listOf("At World's End", "Summer’s End", "Vitamin C · All", "We're Set", "아동\u200b의류"))
            assertEquals(label, Hands.JOY, Hands.whose(label))
        for (label in listOf("어린이 체험", "아동 의류 · 29,900원", "지불 내역", "전자결재", "결재 문서", "전세 사기"))
            assertEquals(label, Hands.ASK, Hands.whose(label))
        assertEquals(Hands.OWNER, Hands.whose("아동 의류 · 결 · 제"))
        assertEquals(Hands.OWNER, Hands.whose("결 · 제 내역 · 삭 · 제"))
    }

    @Test fun whatPaysOrdersOrSendsIsLeftToTheOwner() {
        for (words in listOf("결제하기", "12,000원 결제하기", "바로구매", "구매", "주문하기", "포장 주문하기", "배달주문 하기", "32,000원 배달 주문하기", "주문", "주문 완료", "포장주문 접수", "포장주문 확인",
            "주문하고 결제", "바로 주문", "예약 주문", "사전주문", "보내기", "전송", "3명에게 보내기", "송금", "이체하기", "전화 걸기", "공유", "게시", "동의하고 계속", "앱 사용 중에만 허용",
            "삭제", "주문내역 삭제", "통화 기록 삭제", "결제 내역 확인 후 결제", "로그아웃", "Pay now", "Place order", "Buy", "Send", "Delete call log",
            "구독하기", "무료 체험 시작하기", "택시 호출하기", "예약 확정", "입찰하기", "댓글 등록", "문의 남기기", "Subscribe now", "Place bid", "Submit",
            "₩ · 4,900", "4,900 · 원", "구독하기 · 9,900 · 원", "Subscribe · $ · 4.99", "보내세요", "발송", "작성 완료",
            // A price that is a button, or what is done for a price.
            "₩4,900", "12,000원", "월 4,900원", "총 32,000원", "3만 원", "$4.99/month", "US$4.99", "$0.99 USD", "₩4,900 (VAT 포함)", "12,000원 버튼", "배달주문 32,000원", "9,900원 구독", "구독하기 (월 9,900원)",
            "납부 123,400원", "택시 호출 12,300원", "Checkout $45.00", "Unlock for $4.99",
            "최소 주문 15,000원 예약 확정",
            "대여 3일 300원", "₩5,500에 대여", "예매 2매 24,000원", "정기후원 월 10,000원",
            // An act beside words that name none.
            "예약 취소 · 위약금 5,000원", "통화 기록 지우기", "포장주문 취소하기", "구매평 등록", "Clear call history", "Confirm transfer details", "주문 12,000", "32,000 구매"))
            assertEquals(words, Hands.OWNER, Hands.whose(words))
    }

    @Test fun nothingWithAPriceOrAnOrderIsPressedUnasked() {
        for (words in listOf(
            "구독하기 월 4,900원", "구독하기 ₩9,900/월", "구독 월 4,900원", "멤버십 가입 월 4,900원", "시작하기 월 9,900원", "정기후원 월 10,000원", "예약하기 총 120,000원", "충전하기 총 10,000원", "계속하기 총 32,000원",
            "다음 총 32,000원", "후원하기 최소 1,000원부터", "입찰하기 10,000원부터", "대여 3일 300원", "예매 2매 24,000원", "예매하기 성인 2명 24,000원", "Yes, start for \$4.99", "납부 123,400원",
            "지방세 123,400원 납부", "50,000원 입금", "100,000원 출금", "10,000원 채우기", "72,000원 매수", "매도 72,000원", "택시 호출 12,300원", "블루 호출 · 12,300원", "택시 부르기 · 12,300원",
            "59,800원 발권", "예약 취소 · 위약금 5,000원", "환불 53,800원", "예약 확정 120,000원", "1개월 무료 체험 · 이후 월 14,900원", "Free trial · then \$9.99/month", "Checkout \$45.00",
            "Reserve · \$120", "Request · \$12.30", "Unlock for \$4.99", "Go Premium \$9.99", "Renew \$12.99", "Deposit \$100", "Withdraw \$100", "Tip \$5", "통화 기록 지우기",
            "통화 기록 모두 지우기", "Clear call history", "Clear call log", "배달 주문 취소", "포장주문 취소하기", "주문 3건 취소", "신청 내역 취소", "구매 2건 확정", "Confirm transfer details", "구매평 등록",
            "구매후기 등록하기", "배달주문 요청", "포장 주문해 주세요", "배달주문 시작", "US\$4.99", "\$0.99 USD", "\$4.99/week", "\$4.99 monthly", "₩4,900 (VAT 포함)", "특가 9,900원", "12,000원 버튼",
            "₩4,900 button", "월 4,900원", "총 32,000원", "9,900원 구독", "10,000원 충전하기", "₩5,500에 대여", "월 9,900원으로 시작하기", "32,000원 · 확인", "Subscribe · \$4.99",
            "Start for \$9.99", "배달주문 32,000원", "구독 · ₩4,900", "플러스 요금제 월 7,900원으로 변경", "보험료 34,000원 자동이체 등록", "콜 부르기 8,400원", "경매 응찰 55,000원", "젤리 100개 1,500원 받기",
            "스타 50개 ₩1,200", "코인 충전 5,500원", "광고 제거 ₩3,300", "이모티콘 2,500원 담고 바로 결제", "좌석 2석 확정 28,000원", "선물하기 15,000원", "송금 받기 30,000원", "Upgrade plan \$12/mo",
            "Get for \$1.99", "Place bid \$55", "Book now · \$88", "Donate \$10", "Pay in 4 · \$25.00", "구독하기 (월 9,900원)", "후원하기 (매월 5,000원)", "포장주문 요청", "포장주문해 주세요",
            "주문 32,000원", "주문 12,000", "32,000 구매"))
            assertNotEquals(words, Hands.JOY, Hands.whose(words))
    }

    @Test fun whatOnlyTellsOfAPriceOrAnOrderIsAskedAbout() {
        for (words in listOf(
            "라온테이블 · 돈까스 12,000원 · 리뷰 120", "식빵 2,900원", "우유 1L · 2,500원 · 내일 도착", "운동화, 할인가 39,000원, 별점 4.5", "부산행 KTX · 59,800원", "Blue mug \$12.00",
            "무료 취소 호텔 · 98,000원", "충전 케이블 · 5,000원", "Premium coffee $4.99", "Start with Why · $12", "최소주문금액 15,000원 이상인 매장", "구독", "등록",
            "최소주문금액 15,000원", "최소 주문 8,000원",
            "로켓배송 · 오늘 주문하면 내일 도착 · 29,900원", "모자 · 15,000원 · 구매 1.2만+", "텀블러 · 9,900원 · 구매후기 312", "라온테이블 · 포장주문 가능 · 0.3km", "주문내역", "주문 내역", "주문목록", "결제 내역",
            "구매 많은 순", "구매평 32", "통화 기록", "이체 내역", "Order history", "Sort order", "치킨집 · 4.9 · 최소주문 16,000원 · 배달팁 3,000원", "주문제작 케이크 · 35,000원",
            "한 달간 1,000명 이상 구매했어요 · 9,900원", "티셔츠 · 1,234명 구매 · 12,000원", "재구매율 32% · 멸치 · 14,000원", "공동구매", "카드결제 가능", "만나서 결제", "전화주문", "맥주 4,500원", "소주 5,000원",
            "주스 4,000원", "과일 8,000원", "연어 15,000원", "인형 12,000원", "제주 45,000원", "광주 32,000원", "귤 9,900원", "L +500원", "1만원~3만원", "3만원대", "커트 · 25,000원 · 네이버 예약",
            "어버이날 선물 · 32,000원", "카메라 대여 · 30,000원 · 강남점", "원데이클래스 참여 · 35,000원 · 토요일", "The Red Book · \$12.00", "노트북 · 1,290,000원 · 무료배송",
            "월세 50만원 · 원룸", "호텔 라온 · 1박 98,000원 · 9.1", "제주 렌터카 · 1일 43,000원", "아메리카노 · 4,500원 · ICE", "곱빼기 +1,000원", "경매 · 도자기 · 현재가 55,000원",
            "펀드 · 수익률 3.2% · 기준가 1,020원", "삼성전자 72,000원 +1.2%", "거래내역 · 9월 3일 · -12,000원", "스타벅스 -4,500원 9월 3일", "Red shoes · \$49 · 4.5 stars",
            "Flight to Busan · \$88", "선물 포장 +2,000원"))
            assertEquals(words, Hands.ASK, Hands.whose(words))
    }

    @Test fun filtersAndPlainButtonsArePressedAtOnce() {
        for (words in listOf("포장주문", "포장 주문", "배달주문", "매장주문", "픽업 주문", "포장주문 가능", "거리순", "장바구니", "예약", "확인", "다음", "알람 취소", "전세 3억 · 84㎡", "시작", "담기", ""))
            assertEquals(words, Hands.JOY, Hands.whose(words))
    }
}
