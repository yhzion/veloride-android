package inc.`fun`.joyride.skydive

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpokenControlTest {

    @Test
    fun matchesExactAndSpacingVariants() {
        assertTrue(spokenVariant("목록", "목록"))
        assertTrue(spokenVariant("환경설정", "환경설정"))
        assertTrue(spokenVariant("환경 설정", "환경설정"))
        assertTrue(spokenVariant("화면잠금", "화면 잠금"))
        assertTrue(spokenVariant("새로 고침", "새로고침"))
        assertTrue(spokenVariant("  목  록  ", "목록"))
    }

    @Test
    fun matchesRegularPostObstruentAndPostRTensification() {
        assertTrue(spokenVariant("색쌍", "색상"))
        assertTrue(spokenVariant("환경설쩡", "환경설정"))
        assertTrue(spokenVariant("환경 설쩡", "환경설정"))
        assertTrue(spokenVariant("접쏙", "접속"))
        assertTrue(spokenVariant("확때", "확대"))
        assertTrue(spokenVariant("닫끼", "닫기"))
        assertTrue(spokenVariant("복꾸", "복구"))
        assertTrue(spokenVariant("삭쩨", "삭제"))
        assertTrue(spokenVariant("국빱", "국밥"))
        assertTrue(spokenVariant("찾끼", "찾기"))
        assertTrue(spokenVariant("찯끼", "찾기"))
        assertTrue(spokenVariant("업따", "없다"))
        assertTrue(spokenVariant("박따", "밝다"))
        assertTrue(spokenVariant("일씨정지", "일시정지"))
        assertTrue(spokenVariant("활똥", "활동"))
        assertTrue(spokenVariant("결쩨", "결제"))
        assertTrue(spokenVariant("절쩐", "절전"))
        assertTrue(spokenVariant("접쏙설쩡", "접속설정"))
        assertTrue(spokenVariant("색쌍 변경", "색상변경"))
    }

    @Test
    fun matchesRegularNasalizationAndLiquidization() {
        assertTrue(spokenVariant("몽녹", "목록"))
        assertTrue(spokenVariant("임녁", "입력"))
        assertTrue(spokenVariant("종뇨", "종료"))
        assertTrue(spokenVariant("음냥", "음량"))
        assertTrue(spokenVariant("등녹", "등록"))
        assertTrue(spokenVariant("궁물", "국물"))
        assertTrue(spokenVariant("엄무", "업무"))
        assertTrue(spokenVariant("단는", "닫는"))
        assertTrue(spokenVariant("괄리", "관리"))
        assertTrue(spokenVariant("왈료", "완료"))
        assertTrue(spokenVariant("실래", "실내"))
    }

    @Test
    fun rejectsDistinctWordsAndNonPhoneticEdits() {
        assertFalse(spokenVariant("알림", "알람"))
        assertFalse(spokenVariant("켜기", "끄기"))
        assertFalse(spokenVariant("알림 설정", "알람 설정"))
        assertFalse(spokenVariant("화면 켜기", "화면 끄기"))
        assertFalse(spokenVariant("설정", "설명"))
        assertFalse(spokenVariant("목록", "목적"))
        assertFalse(spokenVariant("입력", "압력"))
        assertFalse(spokenVariant("저장", "정지"))
        assertFalse(spokenVariant("확인", "취소"))
        assertFalse(spokenVariant("환경설정 열어줘", "환경설정"))
    }

    @Test
    fun rejectsUnjustifiedTensingWrongDirectionAndPartialAssimilation() {
        assertFalse(spokenVariant("가끼", "가기"))
        assertFalse(spokenVariant("썰정", "설정"))
        assertFalse(spokenVariant("열끼", "열기"))
        assertFalse(spokenVariant("일빤", "일반"))
        assertFalse(spokenVariant("감쏘", "감소"))
        assertFalse(spokenVariant("안쩐", "안전"))
        assertFalse(spokenVariant("날자", "날짜"))
        assertFalse(spokenVariant("글시", "글씨"))
        assertFalse(spokenVariant("환경설정", "환경설쩡"))
        assertFalse(spokenVariant("색상", "색쌍"))
        assertFalse(spokenVariant("몽록", "목록"))
        assertFalse(spokenVariant("목녹", "목록"))
        assertFalse(spokenVariant("찯기", "찾기"))
    }

    @Test
    fun enforcesLengthBoundsAndHangulSyllablesOnly() {
        assertFalse(spokenVariant("", ""))
        assertFalse(spokenVariant("   ", "   "))
        assertFalse(spokenVariant("홈", "홈"))
        assertFalse(spokenVariant("홈 ", "홈"))
        assertTrue(spokenVariant("가".repeat(20), "가".repeat(20)))
        assertFalse(spokenVariant("가".repeat(21), "가".repeat(21)))
        assertFalse(spokenVariant(" ".repeat(19) + "목록", "목록"))
        assertFalse(spokenVariant("설정1", "설정1"))
        assertFalse(spokenVariant("환경-설정", "환경설정"))
        assertFalse(spokenVariant("설정!", "설정"))
        assertFalse(spokenVariant("WiFi", "WiFi"))
        assertFalse(spokenVariant("ㄱㄴ", "ㄱㄴ"))
        assertFalse(spokenVariant("환경\t설정", "환경설정"))
        assertFalse(spokenVariant("환경\n설정", "환경설정"))
    }
}
