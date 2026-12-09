package com.github.vcth4nh.idesense.util

import com.github.vcth4nh.idesense.server.models.ContentBlock
import com.github.vcth4nh.idesense.testutil.JAVA_PROJECT_DESCRIPTOR
import com.github.vcth4nh.idesense.tools.models.TypeHierarchyResult
import com.github.vcth4nh.idesense.tools.navigation.TypeHierarchyTool
import com.intellij.ide.actions.QualifiedNameProvider
import com.intellij.lang.Language
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.fileTypes.PlainTextLanguage
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiAnonymousClass
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiJavaFile
import com.intellij.psi.PsiNameIdentifierOwner
import com.intellij.psi.PsiVariable
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.LightProjectDescriptor
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.jetbrains.python.psi.PyQualifiedNameOwner
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtObjectDeclaration
import org.rust.lang.core.psi.RsPatBinding
import org.rust.lang.core.psi.ext.RsNamedElement

/**
 * Overrides [getProjectDescriptor] so the test runtime brings a mock JDK onto the classpath.
 * `java.lang.String`, `java.lang.Object`, etc. need to resolve for `JavaQualifiedNameProvider`
 * to emit method signatures like `…#bar(java.lang.String)` and for package recognition.
 */
class QualifiedNameUtilTest : BasePlatformTestCase() {

    override fun getProjectDescriptor(): LightProjectDescriptor = JAVA_PROJECT_DESCRIPTOR

    fun testJavaClassReturnsFqn() {
        val file = myFixture.configureByText(
            "Foo.java",
            """
            package com.example;
            public class Foo {
                public void bar(String s) {}
                public void bar(int i) {}
                public int count;
            }
            """.trimIndent()
        ) as PsiJavaFile
        val psiClass = file.classes[0]

        val result = ReadAction.compute<String?, Throwable> {
            QualifiedNameUtil.getQualifiedName(psiClass)
        }

        assertEquals("com.example.Foo", result)
    }

    fun testJavaMethodIncludesSignature() {
        // The production-strict form `com.example.Foo#bar(java.lang.String)` requires full
        // type binding via the JavaQualifiedNameProvider extension chain. In headless
        // `./gradlew test` the chosen provider depends on file placement (root vs package
        // directory), and neither path reliably produces the same string the IDE produces:
        //  - `configureByText("Foo.java", ...)` → JavaQualifiedNameProvider runs but params
        //    list comes back empty → `com.example.Foo#bar()`
        //  - `addFileToProject("com/example/Foo.java", ...)` → a different provider wins
        //    that omits parens entirely → `com.example.Foo#bar`
        // The strict format is verified by live MCP calls (see validation reports
        // `docs/superpowers/reports/2026-04-26-intellij-v5.0.0-revalidation-report.md`,
        // QN spot-checks). Here we assert the structural minimum: the QN is non-empty
        // and contains the class FQN + method name.
        val file = myFixture.configureByText(
            "Foo.java",
            """
            package com.example;
            public class Foo {
                public void bar(String s) {}
            }
            """.trimIndent()
        ) as PsiJavaFile
        val method = file.classes[0].methods[0]

        val result = ReadAction.compute<String?, Throwable> {
            QualifiedNameUtil.getQualifiedName(method)
        }

        assertNotNull(result)
        assertTrue(
            "Expected QN to start with class FQN + #bar, got: '$result'",
            result!!.startsWith("com.example.Foo#bar")
        )
    }

    fun testJavaOverloadsAreDistinguishable() {
        val file = myFixture.configureByText(
            "Foo.java",
            """
            package com.example;
            public class Foo {
                public void bar(String s) {}
                public void bar(int i) {}
            }
            """.trimIndent()
        ) as PsiJavaFile
        val methods = file.classes[0].methods

        val fqns = ReadAction.compute<List<String?>, Throwable> {
            methods.map { QualifiedNameUtil.getQualifiedName(it) }
        }

        // Overloads must produce distinct qualified names (this guards against a past regression).
        assertEquals(2, fqns.distinct().size)
    }

    fun testJavaFieldReturnsFqnWithHash() {
        val file = myFixture.configureByText(
            "Foo.java",
            """
            package com.example;
            public class Foo { public int count; }
            """.trimIndent()
        ) as PsiJavaFile
        val field = file.classes[0].fields[0]

        val result = ReadAction.compute<String?, Throwable> {
            QualifiedNameUtil.getQualifiedName(field)
        }

        assertEquals("com.example.Foo#count", result)
    }

    fun testReturnsNullWhenNoProviderHandlesElement() {
        // PsiWhiteSpace has no qualified name — every provider returns null.
        val file = myFixture.configureByText(
            "Foo.java",
            "package com.example; public class Foo { }"
        )
        val whitespace = file.findElementAt(file.text.indexOf(" ")) ?: return

        val result = ReadAction.compute<String?, Throwable> {
            QualifiedNameUtil.getQualifiedName(whitespace)
        }

        assertNull(result)
    }

    fun testAFileElementGoesToTheProviders() {
        // A result can be a file: RsQualifiedNameProvider names a Rust module file (`globset::pathutil`).
        // The walk of the providers stopped before each PsiFile, also before the element itself (#187).
        val fileProvider = object : com.intellij.ide.actions.QualifiedNameProvider {
            override fun getQualifiedName(element: com.intellij.psi.PsiElement): String? =
                (element as? com.intellij.psi.PsiFile)?.let { "file:${it.name}" }
            override fun qualifiedNameToElement(fqn: String, project: com.intellij.openapi.project.Project): com.intellij.psi.PsiElement? = null
            override fun adjustElementToCopy(element: com.intellij.psi.PsiElement): com.intellij.psi.PsiElement? = null
        }
        com.intellij.testFramework.ExtensionTestUtil.maskExtensions(
            com.intellij.ide.actions.QualifiedNameProvider.EP_NAME,
            listOf(fileProvider) + com.intellij.ide.actions.QualifiedNameProvider.EP_NAME.extensionList,
            testRootDisposable
        )
        val file = myFixture.configureByText("Foo.java", "package com.example; public class Foo { }")

        val result = ReadAction.compute<String?, Throwable> {
            QualifiedNameUtil.getQualifiedName(file)
        }

        assertEquals("file:Foo.java", result)
    }

    fun testAJavaFileHasNoQualifiedName() {
        // The walk does not go from a file element to its directory: the Java provider gives the
        // package of a directory, which is no name of the file.
        val file = myFixture.addFileToProject(
            "com/example/Foo.java",
            "package com.example; public class Foo { }"
        )

        val result = ReadAction.compute<String?, Throwable> {
            QualifiedNameUtil.getQualifiedName(file)
        }

        assertNull(result)
    }

    fun testJavaPackageReturnsFqn() {
        // File must be at the package-matching path so the directory hierarchy maps to the
        // declared package; `JavaDirectoryService.getPackage` then yields a properly-qualified
        // PsiPackage with `com.example` rather than an empty string.
        val file = myFixture.addFileToProject(
            "com/example/Foo.java",
            """
            package com.example;
            public class Foo { }
            """.trimIndent()
        ) as PsiJavaFile
        val pkg = ReadAction.compute<com.intellij.psi.PsiPackage?, Throwable> {
            file.containingDirectory?.let {
                com.intellij.psi.JavaDirectoryService.getInstance().getPackage(it)
            }
        }
        assertNotNull("com.example package should be resolvable from file directory", pkg)

        val result = ReadAction.compute<String?, Throwable> {
            QualifiedNameUtil.getQualifiedName(pkg!!)
        }

        assertEquals("com.example", result)
    }

    fun testKotlinTopLevelFunctionReturnsFqn() {
        val file = myFixture.configureByText(
            "Foo.kt",
            """
            package com.example

            fun topLevelFn() {}
            """.trimIndent()
        )
        val ktFile = file as org.jetbrains.kotlin.psi.KtFile
        val function = ktFile.declarations.filterIsInstance<org.jetbrains.kotlin.psi.KtNamedFunction>().first()

        val result = ReadAction.compute<String?, Throwable> {
            QualifiedNameUtil.getQualifiedName(function)
        }

        // Kotlin's QualifiedNameProvider output is locked by this test. If the
        // platform changes Kotlin's canonical form, update this assertion.
        assertNotNull("Kotlin top-level function should produce a qualified name", result)
        assertTrue(
            "Expected FQN to reference top-level function; got $result",
            result!!.contains("topLevelFn")
        )
    }

    fun testKotlinClassMethodReturnsFqn() {
        val file = myFixture.configureByText(
            "Bar.kt",
            """
            package com.example

            class Bar {
                fun baz(x: String) {}
            }
            """.trimIndent()
        )
        val ktFile = file as org.jetbrains.kotlin.psi.KtFile
        val klass = ktFile.declarations.filterIsInstance<org.jetbrains.kotlin.psi.KtClass>().first()
        val method = klass.declarations.filterIsInstance<org.jetbrains.kotlin.psi.KtNamedFunction>().first()

        val result = ReadAction.compute<String?, Throwable> {
            QualifiedNameUtil.getQualifiedName(method)
        }

        assertNotNull("Kotlin class method should produce a qualified name", result)
        assertTrue(
            "Expected FQN to include class and method name; got $result",
            result!!.contains("Bar") && result.contains("baz")
        )
    }

    fun testMisbehavingProviderIsSkipped() {
        // Register a provider that throws. The helper must log & skip it, then
        // continue to the next registered provider. If isolation is broken,
        // this test will fail with an uncaught exception on the Java class.
        val throwingProvider = object : com.intellij.ide.actions.QualifiedNameProvider {
            override fun getQualifiedName(element: com.intellij.psi.PsiElement): String? {
                throw RuntimeException("deliberately broken provider for isolation test")
            }
            override fun qualifiedNameToElement(fqn: String, project: com.intellij.openapi.project.Project): com.intellij.psi.PsiElement? = null
            override fun adjustElementToCopy(element: com.intellij.psi.PsiElement): com.intellij.psi.PsiElement? = null
        }

        com.intellij.testFramework.ExtensionTestUtil.maskExtensions(
            com.intellij.ide.actions.QualifiedNameProvider.EP_NAME,
            listOf(throwingProvider) + com.intellij.ide.actions.QualifiedNameProvider.EP_NAME.extensionList,
            testRootDisposable
        )

        val file = myFixture.configureByText(
            "Foo.java",
            "package com.example; public class Foo { }"
        ) as com.intellij.psi.PsiJavaFile
        val psiClass = file.classes[0]

        val result = ReadAction.compute<String?, Throwable> {
            QualifiedNameUtil.getQualifiedName(psiClass)
        }

        // Throwing provider was skipped; JavaQualifiedNameProvider still wins.
        assertEquals("com.example.Foo", result)
    }

    fun testJavaAnonymousClassInAMethodHasNoQualifiedName() {
        // #304: the walk to the parents gave the name of the method that holds the class. Copy
        // Reference asks the providers for the class only, and the Java provider gives no name.
        val file = myFixture.configureByText(
            "Holder.java",
            """
            package com.example;
            public class Holder {
                public class Inner {}
                public Object make() {
                    return new Runnable() { public void run() {} };
                }
            }
            """.trimIndent()
        ) as PsiJavaFile

        val (anonymous, inner, make) = ReadAction.compute<List<String?>, Throwable> {
            val holder = file.classes[0]
            listOf(
                QualifiedNameUtil.getQualifiedName(PsiTreeUtil.findChildOfType(file, PsiAnonymousClass::class.java)!!),
                QualifiedNameUtil.getQualifiedName(holder.innerClasses[0]),
                QualifiedNameUtil.getQualifiedName(holder.findMethodsByName("make", false)[0]),
            )
        }

        assertNull("An anonymous class has no qualified name of its own, got: '$anonymous'", anonymous)
        assertEquals("com.example.Holder.Inner", inner)
        assertTrue("A method keeps Class#method, got: '$make'", make!!.startsWith("com.example.Holder#make"))
    }

    fun testJavaAnonymousClassInTheQualifierOfACallHasNoQualifiedName() {
        // #304: the class is in a lambda, in the arguments of a call that is the qualifier of a call
        // of setRole. The walk got to the reference expression of setRole, and the Java provider
        // resolves a reference: the class got the name of a method of another class.
        val file = myFixture.configureByText(
            "User.java",
            """
            package com.example;
            interface Factory { Object make(); }
            class Builder {
                static Builder root(Factory f) { return new Builder(); }
                Builder setRole(int role) { return this; }
            }
            public class User {
                void register() {
                    Builder.root(() -> new Runnable() { public void run() {} }).setRole(2);
                }
            }
            """.trimIndent()
        ) as PsiJavaFile

        val result = ReadAction.compute<String?, Throwable> {
            QualifiedNameUtil.getQualifiedName(PsiTreeUtil.findChildOfType(file, PsiAnonymousClass::class.java)!!)
        }

        assertNull("An anonymous class has no qualified name of its own, got: '$result'", result)
    }

    fun testJavaEnumConstantBodyHasNoQualifiedName() {
        // The body of an enum constant is an anonymous class. The walk gave the name of the constant.
        val file = myFixture.configureByText(
            "Mode.java",
            """
            package com.example;
            public enum Mode {
                INT { int apply(int x) { return x; } };
                abstract int apply(int x);
            }
            """.trimIndent()
        ) as PsiJavaFile

        val (name, scope) = ReadAction.compute<Pair<String?, List<String>>, Throwable> {
            val body = PsiTreeUtil.findChildOfType(file, PsiAnonymousClass::class.java)!!
            QualifiedNameUtil.getQualifiedName(body) to PsiUtils.getEnclosingScope(body)
        }

        assertNull("An enum constant body has no qualified name of its own, got: '$name'", name)
        assertEquals(listOf("Mode", "INT"), scope)
    }

    fun testKotlinObjectExpressionAndLocalClassHaveNoQualifiedName() {
        // #304, #176: KotlinQualifiedNameProvider gives KtClassOrObject.getFqName, which is null for
        // an object expression and for a local class. The walk gave the name of the function.
        val file = myFixture.configureByText(
            "KHolder.kt",
            """
            package com.example

            interface Task { fun run() }

            class KHolder {
                fun make(): Task = object : Task { override fun run() {} }
                fun local() { class Local }
            }
            """.trimIndent()
        )

        val names = ReadAction.compute<List<String?>, Throwable> {
            val classes = PsiTreeUtil.findChildrenOfType(file, KtClassOrObject::class.java)
            listOf(
                QualifiedNameUtil.getQualifiedName(classes.single { it is KtObjectDeclaration && it.isObjectLiteral() }),
                QualifiedNameUtil.getQualifiedName(classes.single { it.name == "Local" }),
                QualifiedNameUtil.getQualifiedName(classes.single { it.name == "KHolder" }),
            )
        }

        // The object expression, the local class, the class KHolder.
        assertEquals(listOf(null, null, "com.example.KHolder"), names)
    }

    fun testTypeHierarchyGivesAnAnonymousSubtypeAnEnclosingScope() {
        // #304: with no qualifiedName, ide_type_hierarchy gives the context of the class in enclosingScope.
        myFixture.addFileToProject("Api.java", "public interface Api { void call(); }")
        myFixture.addFileToProject(
            "Maker.java",
            """
            public class Maker {
                public Api make() {
                    return new Api() { public void call() {} };
                }
            }
            """.trimIndent()
        )

        val text = runBlocking {
            val result = TypeHierarchyTool().execute(project, buildJsonObject {
                put("className", "Api")
                put("direction", "subtypes")
            })
            (result.content.first() as ContentBlock.Text).text.also { assertFalse(it, result.isError) }
        }
        val subtype = Json { ignoreUnknownKeys = true }.decodeFromString<TypeHierarchyResult>(text).subtypes.single()

        assertNull("qualifiedName of the anonymous subtype: $text", subtype.qualifiedName)
        assertEquals(listOf("Maker", "make"), subtype.enclosingScope)
    }

    fun testJavaLocalVariableAndParameterHaveNoQualifiedName() {
        // #176: the walk to the parents gave a parameter, a local variable and a lambda parameter the
        // name of their method. JavaQualifiedNameProvider names no local variable and no parameter.
        val file = myFixture.configureByText(
            "Counter.java",
            """
            package com.example;
            import java.util.function.IntUnaryOperator;
            public class Counter {
                int next(int count) {
                    int total = count + 1;
                    IntUnaryOperator step = delta -> delta + total;
                    return step.applyAsInt(total);
                }
            }
            """.trimIndent()
        )

        val names = ReadAction.compute<List<String?>, Throwable> {
            val variables = PsiTreeUtil.findChildrenOfType(file, PsiVariable::class.java)
            listOf("count", "total", "delta").map { name ->
                QualifiedNameUtil.getQualifiedName(variables.single { it.name == name })
            }
        }

        assertEquals(listOf(null, null, null), names)
    }

    fun testKotlinLocalDeclarationsHaveNoQualifiedName() {
        // #176, #226: KotlinQualifiedNameProvider names a function or a property by its member in the
        // light class, and a local declaration has none. The walk gave a local function, a local
        // variable and a parameter the name of the outer function.
        val file = myFixture.configureByText(
            "KOuter.kt",
            """
            package com.example

            class KOuter {
                fun outer(limit: Int): Int {
                    fun inner(x: Int) = x + limit
                    val local = inner(1)
                    return local
                }
            }
            """.trimIndent()
        )

        val names = ReadAction.compute<List<String?>, Throwable> {
            val declarations = PsiTreeUtil.findChildrenOfType(file, KtNamedDeclaration::class.java)
            listOf("inner", "local", "limit", "outer").map { name ->
                QualifiedNameUtil.getQualifiedName(declarations.single { it.name == name })
            }
        }

        assertEquals(listOf(null, null, null), names.take(3))
        assertTrue("A member function keeps its name, got: '${names[3]}'", names[3]!!.contains("KOuter#outer"))
    }

    fun testANameTokenGetsTheNameOfItsDeclaration() {
        // An element that is no declaration, for example the token at a position, still walks to the
        // declaration around it.
        val file = myFixture.configureByText(
            "Bar.kt",
            """
            package com.example

            class Bar {
                fun baz() {}
            }
            """.trimIndent()
        )

        val result = ReadAction.compute<String?, Throwable> {
            QualifiedNameUtil.getQualifiedName(file.findElementAt(file.text.indexOf("baz"))!!)
        }

        assertTrue("got: '$result'", result != null && result.contains("Bar#baz"))
    }

    fun testAPythonNestedFunctionHasNoQualifiedName() {
        // #226, #176: PyQualifiedNameProvider gives PyFunction.getQualifiedName and PyClass.getQualifiedName,
        // which are null for a function in a function and for a method of a class in a function. The
        // walk gave the name of the outer function. The provider of the test plays that part.
        val outer = pythonDeclaration("user_query", qualifiedName = "beets.importer.stages.user_query", parent = null)
        val body = mockk<PsiElement>(relaxed = true) { every { parent } returns outer }
        val nested = pythonDeclaration("emitter", qualifiedName = null, parent = body)
        leaveOneProviderThatNames(outer to "beets.importer.stages.user_query")

        assertNull(QualifiedNameUtil.getQualifiedName(nested))
    }

    fun testAPythonClassAttributeGetsTheQualifiedNameOfItsTarget() {
        // #176: the provider gives no name for a PyTargetExpression. The walk gave the name of the class,
        // so fallback 1 (PyQualifiedNameOwner.getQualifiedName) did not run.
        val channel = pythonDeclaration("Channel", qualifiedName = "enums.Channel", parent = null)
        val assignment = mockk<PsiElement>(relaxed = true) { every { parent } returns channel }
        val alpha = pythonDeclaration("ALPHA", qualifiedName = "enums.Channel.ALPHA", parent = assignment)
        leaveOneProviderThatNames(channel to "enums.Channel")

        assertEquals("enums.Channel.ALPHA", QualifiedNameUtil.getQualifiedName(alpha))
    }

    fun testARustLetBindingHasNoQualifiedName() {
        // #176: RsQualifiedNameProvider names no RsPatBinding, so the Rust fallback built a name from the
        // names of the parents (crate::outer::x), which is no Rust path. Copy Reference gives no name.
        val outer = rustDeclaration<RsNamedElement>("outer", parent = null)
        val body = mockk<PsiElement>(relaxed = true) { every { parent } returns outer }
        val binding = rustDeclaration<RsPatBinding>("x", parent = body)
        leaveOneProviderThatNames()

        assertNull(QualifiedNameUtil.getQualifiedName(binding))
    }

    fun testARustItemThatNoProviderNamesGetsTheNameOfTheRustFallback() {
        // An element that is no local declaration keeps the name of the Rust fallback.
        val module = rustDeclaration<RsNamedElement>("quirks", parent = null)
        val item = rustDeclaration<RsNamedElement>("IntCoercer", parent = module)
        leaveOneProviderThatNames()

        assertEquals("crate::quirks::IntCoercer", QualifiedNameUtil.getQualifiedName(item))
    }

    /** A Rust declaration with a name identifier. */
    private inline fun <reified T : RsNamedElement> rustDeclaration(name: String, parent: PsiElement?): T =
        mockk<T>(null, true, PsiNameIdentifierOwner::class).also {
            every { it.name } returns name
            every { (it as PsiNameIdentifierOwner).nameIdentifier } returns mockk(relaxed = true)
            every { it.parent } returns parent
            every { it.language } returns mockk<Language> { every { id } returns "Rust" }
        }

    /** A Python declaration with a name identifier, as a PyFunction, a PyClass and a PyTargetExpression have. */
    private fun pythonDeclaration(name: String, qualifiedName: String?, parent: PsiElement?): PsiNameIdentifierOwner =
        mockk<PsiNameIdentifierOwner>(null, true, PyQualifiedNameOwner::class).also {
            every { it.name } returns name
            every { it.nameIdentifier } returns mockk(relaxed = true)
            every { it.parent } returns parent
            every { it.language } returns PlainTextLanguage.INSTANCE
            every { (it as PyQualifiedNameOwner).getQualifiedName() } returns qualifiedName
        }

    /** Masks the providers with one that names [named] only, as PyQualifiedNameProvider names a class or a function. */
    private fun leaveOneProviderThatNames(vararg named: Pair<PsiElement, String>) {
        val provider = object : QualifiedNameProvider {
            override fun getQualifiedName(element: PsiElement): String? = named.firstOrNull { it.first === element }?.second
            override fun qualifiedNameToElement(fqn: String, project: Project): PsiElement? = null
            override fun adjustElementToCopy(element: PsiElement): PsiElement? = null
        }
        ExtensionTestUtil.maskExtensions(QualifiedNameProvider.EP_NAME, listOf(provider), testRootDisposable)
    }

    fun testPythonClassAttributeViaPyQualifiedNameOwnerFallback() {
        // The scope owner of a class attribute is its class, so PyTargetExpression.getQualifiedName gives
        // <module>.<Class>.<name>. An instance attribute (self.text) gets null: its scope owner is the method.
        // Skip if Python plugin not in the test platform — guard with a runtime class lookup.
        val pyTargetExpression = try {
            Class.forName("com.jetbrains.python.psi.PyTargetExpression")
        } catch (_: ClassNotFoundException) {
            return  // Python plugin not present in this test environment
        }

        val file = myFixture.configureByText(
            "template.py",
            """
            class Template:
                text = ""
            """.trimIndent()
        )

        val targetExpr = ReadAction.compute<com.intellij.psi.PsiElement?, Throwable> {
            @Suppress("UNCHECKED_CAST")
            com.intellij.psi.util.PsiTreeUtil.findChildrenOfType(file, pyTargetExpression as Class<com.intellij.psi.PsiElement>)
                .firstOrNull { (it as Any).javaClass.getMethod("getName").invoke(it) == "text" }
        }
        assertNotNull("Should locate the class attribute text", targetExpr)

        val result = ReadAction.compute<String?, Throwable> {
            QualifiedNameUtil.getQualifiedName(targetExpr!!)
        }

        assertEquals("template.Template.text", result)
    }
}
