package inc.`fun`.joyride

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream

/** Whether a model really looks at pictures: it has to read a random number in one. */
internal class PictureTest {
    private val number = (1000..9999).random().toString()

    fun messages(): JSONArray {
        val picture = Bitmap.createBitmap(320, 160, Bitmap.Config.ARGB_8888)
        Canvas(picture).apply {
            drawColor(Color.WHITE)
            drawText(number, 60f, 108f, Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 88f })
        }
        val jpeg = ByteArrayOutputStream().also { picture.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
        val url = "data:image/jpeg;base64," + Base64.encodeToString(jpeg, Base64.NO_WRAP)
        return JSONArray().put(JSONObject().put("role", "user").put("content", JSONArray()
            .put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", url)))
            .put(JSONObject().put("type", "text").put("text", "Which number is in the picture? Reply with the number only."))))
    }

    fun passed(reply: String) = reply.filter(Char::isDigit) == number
}
