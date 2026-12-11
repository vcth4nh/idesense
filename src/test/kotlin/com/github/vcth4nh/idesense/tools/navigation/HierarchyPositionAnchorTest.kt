package com.github.vcth4nh.idesense.tools.navigation

import com.github.vcth4nh.idesense.server.models.ContentBlock
import com.github.vcth4nh.idesense.server.models.ToolCallResult
import com.github.vcth4nh.idesense.testutil.DiskSourceRoots
import com.github.vcth4nh.idesense.testutil.JAVA_PROJECT_DESCRIPTOR
import com.github.vcth4nh.idesense.tools.models.CallHierarchyResult
import com.intellij.ide.hierarchy.LanguageCallHierarchy
import com.intellij.lang.java.JavaLanguage
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.application.ReadAction
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiMethod
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.testFramework.LightProjectDescriptor
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * A position on the name of a declaration that no method encloses (#443): a class, a field, the
 * `package` line. The editor of the IDE gives the hierarchy provider the declaration at the caret, and
 * the IDE builds no hierarchy where the provider gives no target. The sources are on the disk, because
 * a tool finds the file of a position only on the local file system.
 */
class HierarchyPositionAnchorTest : BasePlatformTestCase() {

    private val json = Json { ignoreUnknownKeys = true }
    private lateinit var roots: DiskSourceRoots

    override fun getProjectDescriptor(): LightProjectDescriptor = JAVA_PROJECT_DESCRIPTOR

    override fun setUp() {
        super.setUp()
        roots = DiskSourceRoots(module)
        roots.add(SRC)
        roots.write(JAVA_FILE, JAVA_SOURCE)
        roots.write(KOTLIN_FILE, KOTLIN_SOURCE)
    }

    override fun tearDown() {
        try {
            roots.removeAll()
        } catch (e: Throwable) {
            addSuppressedException(e)
        } finally {
            super.tearDown()
        }
    }

    // The Java provider gives the default constructor of a class that declares no constructor from
    // IntelliJ IDEA 2026.1 on (`JavaCallHierarchyProvider.getElementForCallHierarchy`,
    // `LightDefaultConstructor.create`). An older provider gives no target for such a class.
    fun testJavaPositionOnClassWithNoConstructorGivesTheResultOfTheSymbol() {
        val byPosition = callHierarchy(position(JAVA_FILE, JAVA_SOURCE, "abstract class Shape", "Shape"))
        val bySymbol = callHierarchy(symbol("demo.Shape"))

        if (javaProviderTargetOf("demo.Shape") is PsiMethod) {
            assertFalse(text(byPosition), byPosition.isError)
            assertEquals(text(bySymbol), text(byPosition))
            val tree = json.decodeFromString<CallHierarchyResult>(text(byPosition))
            assertEquals("Shape()", tree.element.name)
            assertEquals("CONSTRUCTOR", tree.element.kind)
            assertEquals(listOf("Circle(double)", "Rectangle(double, double)"), tree.calls.map { it.name }.sorted())
        } else {
            assertEquals(classErrorAtPosition("demo.Shape"), errorMessage(byPosition))
            assertEquals(classErrorForSymbol("demo.Shape"), errorMessage(bySymbol))
        }
    }

    fun testJavaPositionOnFieldGivesTheTreeOfTheField() {
        val byPosition = callHierarchy(position(JAVA_FILE, JAVA_SOURCE, "double radius;", "radius"))
        val bySymbol = callHierarchy(symbol("demo.Circle#radius"))

        assertFalse(text(byPosition), byPosition.isError)
        assertEquals(text(bySymbol), text(byPosition))
        val tree = json.decodeFromString<CallHierarchyResult>(text(byPosition))
        assertEquals("FIELD", tree.element.kind)
        assertTrue(tree.element.name, tree.element.name.endsWith("radius"))
        // The name can have the class as a prefix (`Circle.area()`), as the node text of the IDE build has it.
        assertEquals(
            listOf("Circle(double)", "area()", "draw()"),
            tree.calls.map { it.name.removePrefix("Circle.") }.distinct().sorted(),
        )
    }

    fun testJavaPositionOnClassWithDeclaredConstructorGivesAnErrorThatNamesTheClassAndItsConstructor() {
        val byPosition = callHierarchy(position(JAVA_FILE, JAVA_SOURCE, "class Circle", "Circle"))

        assertEquals(classErrorAtPosition("demo.Circle") + circleConstructors(), errorMessage(byPosition))
    }

    fun testJavaSymbolOfClassWithDeclaredConstructorGivesAnErrorThatNamesTheClassAndItsConstructor() {
        assertEquals(
            classErrorForSymbol("demo.Circle") + circleConstructors(),
            errorMessage(callHierarchy(symbol("demo.Circle"))),
        )
    }

    fun testJavaClassWithMoreConstructorsThanTheLimitGivesTheCountOfTheOthers() {
        val max = CallHierarchyTool.MAX_LISTED_CONSTRUCTORS
        // Constructor n has n int parameters: Many(), Many(int a0), Many(int a0, int a1), ...
        val parameterCounts = 0 until max + 2
        val declarations = parameterCounts.map { n -> "Many(" + (0 until n).joinToString(", ") { "int a$it" } + ")" }
        val source = "package demo;\n\nclass Many {\n" + declarations.joinToString("") { "    $it {}\n" } + "}\n"
        roots.write(MANY_FILE, source)

        val listed = parameterCounts.take(max).joinToString(", ") { n ->
            "Many(" + List(n) { "int" }.joinToString(", ") + ") at " +
                location(MANY_FILE, source, declarations[n], "Many")
        }
        assertEquals(
            classErrorAtPosition("demo.Many") + " Constructors of this class: $listed and 2 more.",
            errorMessage(callHierarchy(position(MANY_FILE, source, "class Many", "Many"))),
        )
    }

    // A reference that no method encloses: the leaf is no target of the Java provider.
    fun testJavaPositionOnReferenceInFieldInitializerGivesTheNoMethodError() {
        val message = errorMessage(callHierarchy(position(JAVA_FILE, JAVA_SOURCE, "new ArrayList<>()", "ArrayList")))

        assertTrue(message, message.startsWith("No method/function found at position. Named elements on line "))
    }

    fun testJavaTypeHierarchyOutsideEachClassGivesTheNoClassError() {
        for (anchor in listOf(
            position(JAVA_FILE, JAVA_SOURCE, "package demo;", "package"),
            position(JAVA_FILE, JAVA_SOURCE, "package demo;", "demo"),
            position(JAVA_FILE, JAVA_SOURCE, "import java.util.List;", "import"),
        )) {
            assertEquals(anchor.toString(), NO_CLASS, errorMessage(typeHierarchy(anchor)))
        }
    }

    // The Kotlin provider walks up from the element itself (`getCallHierarchyElement`), so a position
    // on a class or property name gave the tree of the symbol before #443 too.
    fun testKotlinPositionOnClassGivesTheResultOfTheSymbol() {
        val byPosition = callHierarchy(position(KOTLIN_FILE, KOTLIN_SOURCE, "open class Base", "Base"))

        assertFalse(text(byPosition), byPosition.isError)
        assertEquals(text(callHierarchy(symbol("demo.Base"))), text(byPosition))
    }

    fun testKotlinPositionOnPropertyGivesTheResultOfTheSymbol() {
        val byPosition = callHierarchy(position(KOTLIN_FILE, KOTLIN_SOURCE, "val size", "size"))

        assertFalse(text(byPosition), byPosition.isError)
        assertEquals(text(callHierarchy(symbol("demo.Base.size"))), text(byPosition))
    }

    // The Kotlin provider gives no target for an interface: it walks up to the file, and gives null there.
    fun testKotlinInterfaceGivesAnErrorThatNamesTheInterface() {
        val byPosition = callHierarchy(position(KOTLIN_FILE, KOTLIN_SOURCE, "interface Named", "Named"))

        assertEquals(classErrorAtPosition("demo.Named"), errorMessage(byPosition))
        assertEquals(classErrorForSymbol("demo.Named"), errorMessage(callHierarchy(symbol("demo.Named"))))
    }

    fun testKotlinTypeHierarchyOnPackageLineGivesTheNoClassError() {
        val anchor = position(KOTLIN_FILE, KOTLIN_SOURCE, "package demo", "package")

        assertEquals(NO_CLASS, errorMessage(typeHierarchy(anchor)))
    }

    /** The target that the Java call hierarchy provider of this IDE gives for the class [qualifiedName]. */
    private fun javaProviderTargetOf(qualifiedName: String) = ReadAction.compute<Any?, RuntimeException> {
        val aClass = JavaPsiFacade.getInstance(project).findClass(qualifiedName, GlobalSearchScope.allScope(project))!!
        val context = SimpleDataContext.builder()
            .add(CommonDataKeys.PROJECT, project)
            .add(CommonDataKeys.PSI_ELEMENT, aClass)
            .build()
        LanguageCallHierarchy.INSTANCE.forLanguage(JavaLanguage.INSTANCE)!!.getTarget(context)
    }

    private fun callHierarchy(anchor: JsonObject): ToolCallResult = runBlocking {
        CallHierarchyTool().execute(project, buildJsonObject {
            anchor.forEach { (key, value) -> put(key, value) }
            put("direction", "callers")
            put("maxDepth", 1)
        })
    }

    private fun typeHierarchy(anchor: JsonObject): ToolCallResult = runBlocking {
        TypeHierarchyTool().execute(project, anchor)
    }

    private fun text(result: ToolCallResult): String = (result.content.single() as ContentBlock.Text).text

    /** The message of a `tool_error` result. */
    private fun errorMessage(result: ToolCallResult): String {
        assertTrue("The call must fail: ${text(result)}", result.isError)
        val body = json.parseToJsonElement(text(result)).jsonObject
        assertEquals(text(result), "tool_error", body["error"]?.jsonPrimitive?.content)
        return body["message"]!!.jsonPrimitive.content
    }

    private fun symbol(name: String) = buildJsonObject { put("symbol", name) }

    /** The position of [name] in the first occurrence of [context] in [source]. */
    private fun position(file: String, source: String, context: String, name: String): JsonObject {
        val start = source.indexOf(context)
        assertTrue(context, start >= 0)
        val offset = start + context.indexOf(name)
        val line = source.substring(0, offset).count { it == '\n' } + 1
        val column = offset - (source.lastIndexOf('\n', offset - 1) + 1) + 1
        return buildJsonObject {
            put("file", file)
            put("line", line)
            put("column", column)
        }
    }

    /** The `file:line:column` of [name] in the first occurrence of [context] in [source]. */
    private fun location(file: String, source: String, context: String, name: String): String {
        val position = position(file, source, context, name)
        return "$file:${position["line"]!!.jsonPrimitive.content}:${position["column"]!!.jsonPrimitive.content}"
    }

    /** The end of the class error for `demo.Circle`: its one constructor with the position of its name. */
    private fun circleConstructors() =
        " Constructors of this class: Circle(double) at ${location(JAVA_FILE, JAVA_SOURCE, "Circle(double radius)", "Circle")}."

    private fun classErrorAtPosition(name: String) =
        "No method/function found at position: '$name' is a class-like declaration and this language's call " +
            "hierarchy does not accept this class. Put the position on a constructor or method/function, or pass " +
            "the name of one in 'symbol'."

    private fun classErrorForSymbol(symbol: String) =
        "No method/function found for symbol '$symbol': it is a class-like declaration and this language's call " +
            "hierarchy does not accept this class. Pass a constructor or method/function name (e.g. '$symbol.method') " +
            "or the file/line/column position of one."

    private companion object {
        const val SRC = "hierarchy-anchor-src"
        const val JAVA_FILE = "$SRC/demo/Normal.java"
        const val KOTLIN_FILE = "$SRC/demo/Boxes.kt"
        const val MANY_FILE = "$SRC/demo/Many.java"
        const val NO_CLASS = "No class found at the specified file/line/column position."

        // Shaped like live-test/fixtures/java/src/main/java/demo/Normal.java.
        val JAVA_SOURCE = """
            package demo;

            import java.util.ArrayList;
            import java.util.List;

            interface Drawable {
                String draw();
            }

            abstract class Shape {
                abstract double area();
            }

            class Circle extends Shape implements Drawable {
                private final double radius;

                Circle(double radius) {
                    this.radius = radius;
                }

                @Override
                double area() {
                    return 3.14159 * radius * radius;
                }

                @Override
                public String draw() {
                    return "circle r=" + radius;
                }
            }

            class Rectangle extends Shape {
                Rectangle(double width, double height) {
                }

                @Override
                double area() {
                    return 0;
                }
            }

            class ShapeCollection {
                private final List<Shape> shapes = new ArrayList<>();

                void add(Shape shape) {
                    shapes.add(shape);
                }
            }

            public class Normal {
                static List<Shape> makeDefaultShapes() {
                    List<Shape> shapes = new ArrayList<>();
                    shapes.add(new Circle(1.0));
                    shapes.add(new Rectangle(2.0, 3.0));
                    return shapes;
                }
            }
        """.trimIndent()

        val KOTLIN_SOURCE = """
            package demo

            interface Named {
                fun name(): String
            }

            open class Base {
                val size: Int = 1
            }

            class Box : Base(), Named {
                override fun name(): String = "box" + size
            }

            fun makeBase(): Base = Base()
        """.trimIndent()
    }
}
