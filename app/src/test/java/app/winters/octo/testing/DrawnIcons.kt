package app.winters.octo.testing

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp
import app.winters.octo.R
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

// Octo's icons read from their own vector files, for the tests that draw
// pictures of real pages: the unit tests run without the app's resources.
// It reads what those files hold, which is groups moved and scaled, and
// paths filled with one color or a straight gradient.
object DrawnIcons {
    private val names = (R.drawable::class.java.fields + app.winters.octo.design.R.drawable::class.java.fields).associate { it.getInt(null) to it.name }
    private val read = HashMap<Int, ImageVector>()

    fun of(id: Int): ImageVector = read.getOrPut(id) {
        val name = names.getValue(id)
        val file = listOf("src/main/res/drawable/$name.xml", "../design/src/main/res/drawable/$name.xml").map(::File).first { it.exists() }
        vector(name, DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).documentElement)
    }

    private fun Element.number(name: String, otherwise: Float = 0f) = getAttribute("android:$name").removeSuffix("dp").toFloatOrNull() ?: otherwise

    private fun Element.parts(): List<Element> = List(childNodes.length) { childNodes.item(it) }.filterIsInstance<Element>()

    private fun color(words: String): Color = if (words.startsWith("#")) Color(android.graphics.Color.parseColor(words)) else Color.White

    private fun vector(name: String, root: Element): ImageVector =
        ImageVector.Builder(name, root.number("width").dp, root.number("height").dp, root.number("viewportWidth"), root.number("viewportHeight")).apply { add(root) }.build()

    private fun ImageVector.Builder.add(within: Element) {
        for (part in within.parts()) {
            when (part.tagName) {
                "group" -> {
                    addGroup(
                        pivotX = part.number("pivotX"),
                        pivotY = part.number("pivotY"),
                        scaleX = part.number("scaleX", 1f),
                        scaleY = part.number("scaleY", 1f),
                        translationX = part.number("translateX"),
                        translationY = part.number("translateY"),
                    )
                    add(part)
                    clearGroup()
                }
                "path" -> addPath(PathParser().parsePathString(part.getAttribute("android:pathData")).toNodes(), fill = fill(part))
            }
        }
    }

    private fun fill(path: Element): Brush {
        val gradient = path.getElementsByTagName("gradient").item(0) as Element? ?: return SolidColor(color(path.getAttribute("android:fillColor")))
        return Brush.linearGradient(
            listOf(color(gradient.getAttribute("android:startColor")), color(gradient.getAttribute("android:endColor"))),
            start = Offset(gradient.number("startX"), gradient.number("startY")),
            end = Offset(gradient.number("endX"), gradient.number("endY")),
        )
    }
}
