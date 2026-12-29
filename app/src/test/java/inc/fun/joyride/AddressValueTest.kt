package inc.`fun`.joyride.skydive

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class AddressValueTest {
    private val input = JSONObject().put("role", "input").put("uri", true)
    private val url = "hTtPs://Example.org:8443/A%2fb/quotes?q=quoted&x=One+Two#Top"
    private val quoted = "\"$url\""

    private fun checkValue(expected: String, value: String, intent: String, vararg originals: String) {
        assertEquals(intent, expected, addressValue(input, value, intent, originals.toList()))
    }

    @Test fun onlyLiveUriInputsAreEligible() {
        for (other in listOf(
            JSONObject(), JSONObject().put("role", "input"),
            JSONObject().put("role", "input").put("uri", false),
            JSONObject().put("role", "button").put("uri", true),
            JSONObject().put("role", "input").put("uri", "true")
        )) {
            assertEquals(quoted, addressValue(other, quoted, "open without quotes", emptyList()))
            assertEquals(url, addressValue(other, url, "include quotes", emptyList()))
        }
    }

    @Test fun navigationRemovesOnlyTheOuterPair() {
        checkValue(url, quoted, "${url}로 이동해")
        checkValue(url, quoted, "open $url")
        checkValue(url, "“$url”", "$url 접속해 줘")
        checkValue(url, quoted, "주소창에 $url 입력하고 이동해")
        checkValue(url, quoted, "${url}으로 가")
        checkValue(url, url, "visit $url")
        val http = "http://Example.org:8080/a/../B?x=%22#Ref"
        checkValue(http, "\"$http\"", "go to $http")
        checkValue(url, quoted, "open $quoted")
        checkValue(url, quoted, "“$url”로 들어가")
        checkValue(url, quoted, "${quoted}을 열어 줘")
        checkValue(
            "https://example.org", "\"https://example.org\"",
            "브라우저에서 새 탭을 열고 주소창에 \"https://example.org\" 입력해서 접속해 줘"
        )
    }

    @Test fun aDestinationAloneOrLiteralTaskDoesNotAuthorizeNavigation() {
        for (intent in listOf(
            "", url, "${url}을", "주소창에 $url 입력해", "$url 검색해 줘",
            "주소창 열어서 $url 그대로 입력해", "주소창 열어서 $url 입력해", "type $url verbatim",
            "open the editor and type $url", "search for $url", "do not open $url", "$url 접속하지 마",
            "주소창에 $quoted 입력해", "$quoted 검색해 줘"
        )) checkValue(quoted, quoted, intent)
        checkValue(url, url, "type $quoted exactly")
        checkValue(url, url, "작은따옴표를 붙여 줘")
        checkValue(url, url, "use single quotes")
        checkValue(quoted, quoted, "open $url or https://other.example/")
        checkValue(quoted, quoted, "open $url", "사이트 열어", "아니 ${url}만 입력해 줘")
    }

    @Test fun rejectsInvalidOrPartialAddressesEvenWithExplicitDirections() {
        for (bad in listOf(
            "", "example.org", "//example.org", "ftp://example.org", "https:example.org",
            "https:///missing", "https://", "https://bad host/", "https://bad_host/",
            "http://example.org:", "https://example.org:65536", "https://example.org:%",
            "https://example.org/%gg", "$url more", " $url", "$url ", quoted,
            "'$url'", "\"$url", "$url\"", "“$url\"", "$url\n"
        )) {
            checkValue(bad, bad, "open with double quotes")
            checkValue("\"$bad\"", "\"$bad\"", "따옴표 없이 접속해")
        }
    }

    @Test fun spokenInclusionAddsOnePairEvenForAnExplicitTypingTask() {
        checkValue(quoted, url, "큰따옴표 $url 큰따옴표 입력해")
        for (request in listOf(
            "큰따옴표를 포함해서", "큰 따옴표로 감싸서", "더블 쿼트로 묶어",
            "인용 부호를 붙여 줘", "쿼테이션 마크까지", "quotes를 넣어서",
            "따옴표를 앞뒤에 붙여서", "큰따옴표로 둘러싸 줘",
            "double quotes로 감싸 줘", "quoted", "with double quotes", "in quotation marks",
            "따옴표 빼지 말고", "don't remove the quotes"
        )) {
            checkValue(quoted, url, "$url $request 그대로 입력해")
            checkValue(quoted, quoted, "$url $request 열어 줘")
        }
    }

    @Test fun omissionAndNegatedInclusionOverrideLiteralQuotes() {
        for (request in listOf(
            "큰따옴표는 빼고", "더블 쿼트 없이", "인용 부호를 제거해",
            "쿼테이션 마크 제외하고", "따옴표 붙이지 마", "따옴표로 감싸지 말고",
            "따옴표 포함하지 말고", "quotes를 안 넣고", "double quotes로 묶지 마",
            "따옴표를 절대 넣지 마", "따옴표로 둘러싸지 말아 줘",
            "without quotes", "no double quotes", "not quoted", "do not include quotes"
        )) {
            checkValue(url, quoted, "${quoted}을 $request 검색해")
            checkValue(url, url, "$url $request 입력해")
        }
    }

    @Test fun followUpAndCorrectionsKeepTheirOwnOrderAndPunctuation() {
        checkValue(url, quoted, "open $quoted", "사이트 열어 줘", "${url}로")
        checkValue(quoted, quoted, "open $url", "사이트 열어 줘", "${quoted}으로")
        checkValue(quoted, url, "open without quotes", "열어 줘", url, "아니 따옴표 붙여")
        checkValue(url, quoted, "open with quotes", "따옴표 넣어", url, "아니 따옴표는 빼")
        checkValue(url, quoted, "open $quoted", "open $quoted", "without quotes")
        checkValue(quoted, url, "open $url", "without quotes", url, "아니 큰따옴표 포함해")
        checkValue(quoted, url, "open $url", "큰따옴표로 감싸 줘", url)
        checkValue(quoted, url, "따옴표 빼고 아니 큰따옴표 넣어 줘")
        checkValue(url, quoted, "quoted, actually without quotes")
    }

    @Test fun clearFollowUpNavigationIgnoresEarlierQuoteDirections() {
        val target = "https://example.org"
        val earlier = "$target 따옴표 포함해서 검색해 줘"
        for (followUp in listOf(
            "이제 그 주소로 들어가 줘",
            "$target 열어 줘",
            "그 사이트에 접속해 줘",
            "그 링크로 들어가 줘",
            "그 페이지에 들어가 줘",
            "이제 거기로 가 줘",
            "go there",
            "open that address",
            "visit that site",
            "open that link",
            "load that page",
            "open that URL"
        )) {
            checkValue(target, target, "open $target", earlier, followUp)
            checkValue(target, "\"$target\"", "open \"$target\"", earlier, followUp)
        }
        checkValue("\"$target\"", target, "open $target", earlier, "이제 따옴표 포함해서 그 주소로 들어가 줘")
        checkValue(target, "\"$target\"", "open \"$target\"", earlier, "이제 \"$target\"로 들어가 줘")
    }

    @Test fun navigationWithoutAddressDestinationKeepsEarlierQuoteDirections() {
        val target = "https://example.org"
        val earlier = "$target 따옴표 포함해서 검색해 줘"
        for (remark in listOf(
            "크롬으로 열어 줘",
            "새 탭 열어서 해 줘",
            "아니 크롬 열어서 해 줘",
            "새 페이지에서 열어 줘",
            "크롬으로 열어 줄래?"
        )) {
            checkValue("\"$target\"", target, "open $target", earlier, remark)
            checkValue("\"$target\"", "\"$target\"", "open \"$target\"", earlier, remark)
        }
        for (literal in listOf("검색해 줘", "그대로 입력해")) {
            checkValue("\"$target\"", "\"$target\"", "open $target", "\"$target\" $literal", "크롬으로 열어 줘")
        }
    }

    @Test fun schemeInstructionsNeverChangeTheAddressOrTheQuoteDirection() {
        val http = "http://example.org/Case"
        checkValue(http, "\"$http\"", "따옴표 없이 https 붙여서 열어")
        checkValue(quoted, url, "큰따옴표 넣고 https 빼고 입력해")
        checkValue(url, quoted, "https 붙여서 ${url}로 가 줘")
        checkValue(quoted, quoted, "https 붙여서 ${url}을")
        checkValue(quoted, quoted, "https 빼고 $url 입력해")
        checkValue("example.org", "example.org", "https 붙여서 따옴표로 감싸")
    }

    @Test fun urlComponentsAreNeverCommands() {
        for (part in listOf("/quotes", "/quoted", "?q=without+quotes", "?q=열어", "#접속")) {
            val link = "https://example.org$part"
            checkValue(link, link, "open $link")
            checkValue(link, "\"$link\"", "visit $link")
            checkValue("\"$link\"", "\"$link\"", link)
            checkValue("\"$link\"", link, "큰따옴표를 붙여서 $link 입력해")
        }
    }
}
