package inc.`fun`.joyride.skydive

import org.junit.Assert.*
import org.junit.Test

class HandsTest {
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

    @Test fun whatPaysOrdersOrSendsIsLeftToTheOwner() {
        for (words in listOf("결제하기", "12,000원 결제하기", "바로구매", "구매", "주문하기", "포장 주문하기", "배달주문 하기", "32,000원 배달 주문하기", "주문", "주문 완료", "포장주문 접수", "포장주문 확인",
            "주문하고 결제", "바로 주문", "예약 주문", "사전주문", "보내기", "전송", "3명에게 보내기", "송금", "이체하기", "전화 걸기", "공유", "게시", "동의하고 계속", "앱 사용 중에만 허용",
            "삭제", "주문내역 삭제", "통화 기록 삭제", "결제 내역 확인 후 결제", "로그아웃", "Pay now", "Place order", "Buy", "Send", "Delete call log",
            // A price that is a button, or what is done for a price.
            "₩4,900", "12,000원", "월 4,900원", "총 32,000원", "3만 원", "$4.99/month", "배달주문 32,000원", "9,900원 구독", "구독 · ₩4,900", "10,000원 충전하기", "5,000원 후원", "₩5,500에 대여",
            "월 9,900원으로 시작하기", "32,000원 · 확인", "Subscribe · $4.99", "$2.99 Rent", "성인 2명 24,000원 예매하기", "Start for $9.99"))
            assertTrue(words, Hands.ownHand(words))
    }

    @Test fun whatOnlyTellsOfAPriceOrAnOrderIsPressed() {
        for (words in listOf("라온테이블 · 돈까스 12,000원 · 리뷰 120", "식빵 2,900원", "우유 1L · 2,500원 · 내일 도착", "운동화, 할인가 39,000원, 별점 4.5", "부산행 KTX · 59,800원", "Blue mug $12.00",
            "로켓배송 · 오늘 주문하면 내일 도착 · 29,900원", "모자 · 15,000원 · 구매 1.2만+", "텀블러 · 9,900원 · 구매후기 312",
            "포장주문", "포장 주문", "배달주문", "매장주문", "픽업 주문", "포장주문 가능", "라온테이블 · 포장주문 가능 · 0.3km", "주문내역", "주문 내역", "주문목록", "결제 내역", "구매 많은 순", "구매평 32",
            "통화 기록", "이체 내역", "Order history", "Sort order", "거리순", "장바구니", "예약", "확인", "다음", "구독"))
            assertFalse(words, Hands.ownHand(words))
    }
}
