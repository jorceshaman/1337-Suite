package com.danielsapps.suite1337.core.ui

import com.danielsapps.suite1337.ui.explorer.viewers.CodeLanguage
import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.regex.Pattern
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.w3c.dom.Element

class I18nTranslationQueueAndLocalePickerTest {

    @Rule
    @JvmField
    val tempFolder = TemporaryFolder()

    private fun repoRoot(): File {
        val cwd = File(".").canonicalFile
        return when {
            File(cwd, "tools/i18n/stage_string_changes.py").isFile -> cwd
            cwd.parentFile != null && File(cwd.parentFile, "tools/i18n/stage_string_changes.py").isFile -> cwd.parentFile
            else -> error("Could not locate repository root from ${cwd.absolutePath}")
        }
    }

    private val scriptCounter = AtomicInteger(0)

    private fun runPython(
        script: String,
        workingDir: File = repoRoot(),
        clearApiKeys: Boolean = true
    ): Pair<Int, String> {
        val scriptFile = tempFolder.newFile("i18n_test_${scriptCounter.incrementAndGet()}.py")
        scriptFile.writeText(script, StandardCharsets.UTF_8)
        val pb = ProcessBuilder("python", scriptFile.absolutePath)
            .directory(workingDir)
            .redirectErrorStream(true)
        if (clearApiKeys) {
            pb.environment().remove("GOOGLE_TRANSLATE_API_KEY")
            pb.environment().remove("GEMINI_API_KEY")
        }
        val process = pb.start()
        val output = process.inputStream.bufferedReader(StandardCharsets.UTF_8).readText()
        val code = process.waitFor()
        return code to output
    }

    @Test
    fun tokenShielding_xmlEscaping_placeholderParity_andKeylessDefaults() {
        val root = repoRoot()
        val py = """
            import sys
            sys.path.insert(0, r'${File(root, "tools/i18n").absolutePath}')
            import i18n_common as ic
            import translate_pending as tp

            glossary = (
                '1337 Suite', 'Chromecast', 'TrueNAS', 'HexOS', 'ONNX', 'FFmpeg',
                'SMB', 'Cryptomator', 'RomM', '3MF', 'G-code'
            )
            g_re = ic.build_glossary_regex(glossary)
            src = 'Open 1337 Suite on TrueNAS/HexOS via SMB & Cryptomator\nCast %1${'$'}s (%2${'$'}d%%) with Chromecast, ONNX, FFmpeg, RomM, 3MF, G-code.'
            shielded, tokens = ic.shield_text(src, glossary_re=g_re)
            for must_hide in ['%1${'$'}s', '%2${'$'}d', '%%', '1337 Suite', 'Chromecast', 'TrueNAS', 'HexOS', 'ONNX', 'FFmpeg', 'SMB', 'Cryptomator', 'RomM', '3MF', 'G-code', '\n']:
                assert must_hide not in shielded, f'Leak: {must_hide} in {shielded}'
            restored = ic.unshield_text(shielded, tokens)
            assert restored == src, f'Mismatch:\n{restored}\n!=\n{src}'

            xml_esc, unfmt = ic.serialize_android_xml_text("Don't break \"A & B\" <tag>\n@ref", preserve_quotes=False, had_positional_specs=False)
            assert r"\'" in xml_esc and r'\"' in xml_esc and '&amp;' in xml_esc and '&lt;' in xml_esc and r'\n' in xml_esc, xml_esc
            assert not unfmt

            at_esc, _ = ic.serialize_android_xml_text("@string/foo", preserve_quotes=False, had_positional_specs=False)
            assert at_esc.startswith(r'\@'), at_esc

            entry = {'id': 'string:s', 'type': 'string', 'name': 's', 'file': 'strings_t.xml', 'value': 'Hi %1${'$'}s (%2${'$'}d)', 'preserve_quotes': False}
            bad_xml = '<?xml version="1.0" encoding="utf-8"?><resources><string name="s">Hi %1${'$'}s</string></resources>'
            errs = ic.validate_locale_xml(bad_xml, [entry], 'values-de')
            assert any('placeholder mismatch' in e for e in errs), errs

            apos_xml = '<?xml version="1.0" encoding="utf-8"?><resources><string name="s">Don\'t %1${'$'}s %2${'$'}d</string></resources>'
            assert any('apostrophe' in e for e in ic.validate_locale_xml(apos_xml, [entry], 'values-de'))

            amp_xml = '<?xml version="1.0" encoding="utf-8"?><resources><string name="s">A & B %1${'$'}s %2${'$'}d</string></resources>'
            assert any('&' in e for e in ic.validate_locale_xml(amp_xml, [entry], 'values-de'))

            tr = tp.HttpTranslator()
            assert tr.is_keyless_gtx
            assert abs(tr._pacing_min_sec - 1.2) < 1e-6 and abs(tr._pacing_max_sec - 2.0) < 1e-6
            print('OK_SHIELDING')
        """.trimIndent()

        val (exitCode, output) = runPython(py)
        assertEquals("Python shielding test failed:\n$output", 0, exitCode)
        assertTrue(output, output.contains("OK_SHIELDING"))
    }

    @Test
    fun cldr42PluralInflection_andRepresentativeIntRestoration() {
        val root = repoRoot()
        val py = """
            import sys
            sys.path.insert(0, r'${File(root, "tools/i18n").absolutePath}')
            import i18n_common as ic

            assert ic.get_cldr_quantities('values-ar') == ('zero', 'one', 'two', 'few', 'many', 'other')
            assert ic.get_cldr_quantities('values-ru') == ('one', 'few', 'many', 'other')
            assert ic.get_cldr_quantities('values-iw') == ('one', 'two', 'other')
            assert ic.get_cldr_quantities('values-ja') == ('other',)
            assert ic.get_cldr_quantities('values-zh-rCN') == ('other',)
            assert ic.get_cldr_quantities('values-mt') == ('one', 'two', 'few', 'many', 'other')
            assert ic.get_cldr_quantities('values-bn') == ('one', 'other')
            assert ic.get_cldr_quantities('values-b+fil') == ('one', 'other')

            en = {'one': '%1${'$'}d file', 'other': '%1${'$'}d files'}
            for qty, expected_int in [('zero', '0'), ('one', '1'), ('two', '2'), ('few', '3'), ('many', '11'), ('other', '100')]:
                probe, toks, spec, rep, _ = ic.prepare_plural_probe(en, qty, None)
                assert spec == '%1${'$'}d' and expected_int in probe, (qty, probe)
                restored = ic.restore_plural_probe(probe, toks, spec, rep)
                assert restored == ('%1${'$'}d file' if qty == 'one' else '%1${'$'}d files'), restored

            # Arabic-Indic digit restoration (١١ -> %1${'$'}d)
            probe, toks, spec, rep, _ = ic.prepare_plural_probe(en, 'many', None)
            assert ic.restore_plural_probe('١١ ملفا', toks, spec, rep) == '%1${'$'}d ملفا'

            # Maltese hyphenated and Bengali agglutinative suffixes
            probe_mt, toks_mt, spec_mt, rep_mt, _ = ic.prepare_plural_probe(en, 'many', None)
            assert ic.restore_plural_probe('11-il fajl', toks_mt, spec_mt, rep_mt) == '%1${'$'}d-il fajl'
            probe_bn, toks_bn, spec_bn, rep_bn, _ = ic.prepare_plural_probe(en, 'two', None)
            assert ic.restore_plural_probe('2টি ফাইল', toks_bn, spec_bn, rep_bn) == '%1${'$'}dটি ফাইল'

            # Hebrew spelled-out word triggers shielded fallback (returns None)
            probe_he, toks_he, spec_he, rep_he, _ = ic.prepare_plural_probe(en, 'one', None)
            assert ic.restore_plural_probe('קובץ אחד', toks_he, spec_he, rep_he) is None

            # Multi-arg plural selects %2${'$'}d (closest before first diff)
            multi = {'one': 'Page %1${'$'}d • %2${'$'}d row (%3${'$'}d ms)', 'other': 'Page %1${'$'}d • %2${'$'}d rows (%3${'$'}d ms)'}
            assert ic.select_plural_quantity_spec(multi) == '%2${'$'}d'

            # Pre-existing literals ("100%%", "50", "2") stay shielded during plural inflection
            lit = {'one': 'Selected Photos: %1${'$'}d / 50 (minimum 2)', 'other': 'Selected Photos: %1${'$'}d / 50 (minimum 2)'}
            p_lit, t_lit, s_lit, r_lit, _ = ic.prepare_plural_probe(lit, 'few', None)
            assert '3' in p_lit and '50' not in p_lit and ' 2' not in p_lit, p_lit
            assert ic.restore_plural_probe(p_lit, t_lit, s_lit, r_lit) == 'Selected Photos: %1${'$'}d / 50 (minimum 2)'
            print('OK_PLURALS')
        """.trimIndent()

        val (exitCode, output) = runPython(py)
        assertEquals("Python plurals test failed:\n$output", 0, exitCode)
        assertTrue(output, output.contains("OK_PLURALS"))
    }

    @Test
    fun stageStringChanges_detectsAddModifyDelete_andIgnoresNonTranslatable() {
        val root = repoRoot()
        val stageScript = File(root, "tools/i18n/stage_string_changes.py").absolutePath
        val resDir = tempFolder.newFolder("res_stage")
        val valuesDir = File(resDir, "values").apply { mkdirs() }
        val lockFile = File(tempFolder.root, "lock.json")
        val pendingFile = File(tempFolder.root, "pending.json")
        val xmlFile = File(valuesDir, "strings_sample.xml")

        xmlFile.writeText(
            """
            <?xml version="1.0" encoding="utf-8"?>
            <resources>
                <string name="brand_keep" translatable="false">1337 Suite</string>
                <string name="hello">Hello %1${'$'}s</string>
                <string name="bye">Goodbye</string>
            </resources>
            """.trimIndent(),
            StandardCharsets.UTF_8
        )

        val py1 = """
            import json, subprocess, sys
            r = subprocess.run([sys.executable, r'$stageScript', '--res-dir', r'${resDir.absolutePath}', '--lock-file', r'${lockFile.absolutePath}', '--pending-file', r'${pendingFile.absolutePath}'], capture_output=True, text=True)
            assert r.returncode == 0, r.stderr
            p = json.load(open(r'${pendingFile.absolutePath}', encoding='utf-8'))
            assert sorted(p['upsert'].keys()) == ['string:bye', 'string:hello'], p
            assert p['delete'] == [], p
            assert 'string:brand_keep' not in p['upsert']
            # Seed lock with initial state, then modify hello, delete bye, add new_key
            import sys as _s; _s.path.insert(0, r'${File(root, "tools/i18n").absolutePath}')
            import i18n_common as ic
            entries, _ = ic.parse_base_resources(ic.Path(r'${valuesDir.absolutePath}'))
            ic.write_json(ic.Path(r'${lockFile.absolutePath}'), {'schema_version': 1, 'source_files_sha256': ic.compute_source_files_sha256(ic.Path(r'${valuesDir.absolutePath}')), 'entries': entries})
            print('OK_STAGE_INIT')
        """.trimIndent()
        val (c1, o1) = runPython(py1)
        assertEquals("Initial staging failed:\n$o1", 0, c1)
        assertTrue(o1, o1.contains("OK_STAGE_INIT"))

        xmlFile.writeText(
            """
            <?xml version="1.0" encoding="utf-8"?>
            <resources>
                <string name="brand_keep" translatable="false">1337 Suite</string>
                <string name="hello">Welcome %1${'$'}s</string>
                <string name="new_key">Added item</string>
            </resources>
            """.trimIndent(),
            StandardCharsets.UTF_8
        )

        val py2 = """
            import json, subprocess, sys
            r = subprocess.run([sys.executable, r'$stageScript', '--res-dir', r'${resDir.absolutePath}', '--lock-file', r'${lockFile.absolutePath}', '--pending-file', r'${pendingFile.absolutePath}'], capture_output=True, text=True)
            assert r.returncode == 0, r.stderr
            p = json.load(open(r'${pendingFile.absolutePath}', encoding='utf-8'))
            assert sorted(p['upsert'].keys()) == ['string:hello', 'string:new_key'], p
            assert [d['id'] for d in p['delete']] == ['string:bye'], p
            print('OK_STAGE_DIFF')
        """.trimIndent()
        val (c2, o2) = runPython(py2)
        assertEquals("Diff staging failed:\n$o2", 0, c2)
        assertTrue(o2, o2.contains("OK_STAGE_DIFF"))
    }

    @Test
    fun translatePending_endToEndDrain_cacheHit_pruning_andStrictVsDebugModes() {
        val root = repoRoot()
        val translateScript = File(root, "tools/i18n/translate_pending.py").absolutePath
        val resDir = tempFolder.newFolder("res_drain")
        val valuesDir = File(resDir, "values").apply { mkdirs() }
        val lockFile = File(tempFolder.root, "lock.json")
        val pendingFile = File(tempFolder.root, "pending.json")
        val cacheFile = File(tempFolder.root, ".translation_cache.sqlite")
        val xmlFile = File(valuesDir, "strings_sample.xml")

        xmlFile.writeText(
            """
            <?xml version="1.0" encoding="utf-8"?>
            <resources>
                <string name="greet">Hello %1${'$'}s</string>
                <string name="remove_me">Old string</string>
                <plurals name="items">
                    <item quantity="one">%1${'$'}d item</item>
                    <item quantity="other">%1${'$'}d items</item>
                </plurals>
            </resources>
            """.trimIndent(),
            StandardCharsets.UTF_8
        )

        val statusOverride = AtomicInteger(200)
        val requestsByLang = ConcurrentHashMap<String, AtomicInteger>()
        val totalRequests = AtomicInteger(0)

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val serverExecutor = java.util.concurrent.Executors.newCachedThreadPool()
        server.executor = serverExecutor
        val port = server.address.port
        val markerPattern = Pattern.compile("(\u27e6X1337I\\d+\u27e7)")
        server.createContext("/translate_a/single") { exchange ->
            val code = statusOverride.get()
            totalRequests.incrementAndGet()
            val form = exchange.requestBody.bufferedReader(StandardCharsets.UTF_8).readText()
            if (code != 200) {
                exchange.responseHeaders.add("Connection", "close")
                if (code == 302) exchange.responseHeaders.add("Location", "https://example.invalid/blocked")
                exchange.sendResponseHeaders(code, -1)
                exchange.close()
                return@createContext
            }
            val params = form.split('&').mapNotNull { kv ->
                val idx = kv.indexOf('=')
                if (idx <= 0) null
                else URLDecoder.decode(kv.substring(0, idx), "UTF-8") to URLDecoder.decode(kv.substring(idx + 1), "UTF-8")
            }.toMap()
            val tl = params["tl"].orEmpty()
            val q = params["q"].orEmpty()
            requestsByLang.computeIfAbsent(tl) { AtomicInteger(0) }.incrementAndGet()
            val translated = q.split('\n').joinToString("\n") { line ->
                val m = markerPattern.matcher(line)
                if (m.find() && m.start() == 0) {
                    val prefix = m.group(1)
                    "$prefix [$tl] ${line.substring(m.end()).trim()}"
                } else {
                    "[$tl] $line"
                }
            }
            val escaped = translated
                .replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
            val json = "[[[\"$escaped\",\"orig\",null,null,1]],null,\"en\"]"
            val bytes = json.toByteArray(StandardCharsets.UTF_8)
            exchange.responseHeaders.add("Content-Type", "application/json; charset=UTF-8")
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()

        try {
            val endpoint = "http://127.0.0.1:$port/translate_a/single"

            // 1. Full initial drain across all 60 values-* folders (59 API locales; tl mirrored to b+fil)
            val (c1, o1) = runPython(
                """
                import subprocess, sys
                r = subprocess.run([
                    sys.executable, r'$translateScript',
                    '--res-dir', r'${resDir.absolutePath}',
                    '--lock-file', r'${lockFile.absolutePath}',
                    '--pending-file', r'${pendingFile.absolutePath}',
                    '--cache-file', r'${cacheFile.absolutePath}',
                    '--endpoint-url', '$endpoint',
                    '--mode', 'strict', '--workers', '2', '--pacing', '0'
                ], capture_output=True, text=True)
                print(r.stdout + r.stderr)
                raise SystemExit(r.returncode)
                """.trimIndent()
            )
            assertEquals("Initial drain failed:\n$o1", 0, c1)
            assertEquals("{}", pendingFile.readText(StandardCharsets.UTF_8).trim())
            assertTrue(lockFile.readText(StandardCharsets.UTF_8).contains("string:greet"))
            assertEquals(1, requestsByLang["tl"]?.get())
            val dirs = resDir.listFiles { f -> f.isDirectory && f.name.startsWith("values-") }.orEmpty()
            assertEquals(60, dirs.size)
            assertTrue(File(resDir, "values-b+fil/strings_sample.xml").readText(StandardCharsets.UTF_8).contains("[tl]"))
            assertTrue(File(resDir, "values-tl/strings_sample.xml").readText(StandardCharsets.UTF_8).contains("[tl]"))
            assertTrue(File(resDir, "values-iw/strings_sample.xml").readText(StandardCharsets.UTF_8).contains("[he]"))
            assertTrue(File(resDir, "values-in/strings_sample.xml").readText(StandardCharsets.UTF_8).contains("[id]"))
            assertTrue(File(resDir, "values-nb/strings_sample.xml").readText(StandardCharsets.UTF_8).contains("[no]"))
            assertTrue(File(resDir, "values-zh-rCN/strings_sample.xml").readText(StandardCharsets.UTF_8).contains("[zh-CN]"))
            assertTrue(File(resDir, "values-zh-rTW/strings_sample.xml").readText(StandardCharsets.UTF_8).contains("[zh-TW]"))

            // 2. Delete a generated file and re-run -> SQLite cache serves it with zero HTTP calls
            File(resDir, "values-fr/strings_sample.xml").delete()
            val reqsBeforeCacheHit = totalRequests.get()
            val (c2, o2) = runPython(
                """
                import subprocess, sys
                r = subprocess.run([
                    sys.executable, r'$translateScript',
                    '--res-dir', r'${resDir.absolutePath}',
                    '--lock-file', r'${lockFile.absolutePath}',
                    '--pending-file', r'${pendingFile.absolutePath}',
                    '--cache-file', r'${cacheFile.absolutePath}',
                    '--endpoint-url', '$endpoint',
                    '--mode', 'strict', '--workers', '2', '--pacing', '0'
                ], capture_output=True, text=True)
                print(r.stdout + r.stderr)
                raise SystemExit(r.returncode)
                """.trimIndent()
            )
            assertEquals("Cache replay failed:\n$o2", 0, c2)
            assertEquals(reqsBeforeCacheHit, totalRequests.get())
            assertTrue(File(resDir, "values-fr/strings_sample.xml").isFile)

            // 3. Remove `remove_me`, verify pruning across all 60 folders
            xmlFile.writeText(
                """
                <?xml version="1.0" encoding="utf-8"?>
                <resources>
                    <string name="greet">Hello %1${'$'}s</string>
                    <plurals name="items">
                        <item quantity="one">%1${'$'}d item</item>
                        <item quantity="other">%1${'$'}d items</item>
                    </plurals>
                </resources>
                """.trimIndent(),
                StandardCharsets.UTF_8
            )
            val (c3, o3) = runPython(
                """
                import subprocess, sys
                r = subprocess.run([
                    sys.executable, r'$translateScript',
                    '--res-dir', r'${resDir.absolutePath}',
                    '--lock-file', r'${lockFile.absolutePath}',
                    '--pending-file', r'${pendingFile.absolutePath}',
                    '--cache-file', r'${cacheFile.absolutePath}',
                    '--endpoint-url', '$endpoint',
                    '--mode', 'strict', '--workers', '2', '--pacing', '0'
                ], capture_output=True, text=True)
                print(r.stdout + r.stderr)
                raise SystemExit(r.returncode)
                """.trimIndent()
            )
            assertEquals("Pruning drain failed:\n$o3", 0, c3)
            for (d in dirs) {
                assertFalse(
                    "Deleted key leaked in ${d.name}",
                    File(d, "strings_sample.xml").readText(StandardCharsets.UTF_8).contains("remove_me")
                )
            }

            // 4. Add new string while server returns 302 -> strict fails closed; debug keeps queue un-cleared
            xmlFile.writeText(
                """
                <?xml version="1.0" encoding="utf-8"?>
                <resources>
                    <string name="greet">Hello %1${'$'}s</string>
                    <string name="brand_new">Brand new text</string>
                    <plurals name="items">
                        <item quantity="one">%1${'$'}d item</item>
                        <item quantity="other">%1${'$'}d items</item>
                    </plurals>
                </resources>
                """.trimIndent(),
                StandardCharsets.UTF_8
            )
            statusOverride.set(302)
            val (cStrict, oStrict) = runPython(
                """
                import subprocess, sys
                r = subprocess.run([
                    sys.executable, r'$translateScript',
                    '--res-dir', r'${resDir.absolutePath}',
                    '--lock-file', r'${lockFile.absolutePath}',
                    '--pending-file', r'${pendingFile.absolutePath}',
                    '--cache-file', r'${cacheFile.absolutePath}',
                    '--endpoint-url', '$endpoint',
                    '--mode', 'strict', '--workers', '1', '--pacing', '0'
                ], capture_output=True, text=True)
                print(r.stdout + r.stderr)
                raise SystemExit(r.returncode)
                """.trimIndent()
            )
            assertNotEquals("Strict mode must fail closed on HTTP 302", 0, cStrict)
            assertTrue(oStrict, oStrict.contains("302"))
            assertTrue(pendingFile.readText(StandardCharsets.UTF_8).contains("brand_new"))
            assertFalse(lockFile.readText(StandardCharsets.UTF_8).contains("brand_new"))

            val (cDebug, oDebug) = runPython(
                """
                import subprocess, sys
                r = subprocess.run([
                    sys.executable, r'$translateScript',
                    '--res-dir', r'${resDir.absolutePath}',
                    '--lock-file', r'${lockFile.absolutePath}',
                    '--pending-file', r'${pendingFile.absolutePath}',
                    '--cache-file', r'${cacheFile.absolutePath}',
                    '--endpoint-url', '$endpoint',
                    '--mode', 'debug', '--offline'
                ], capture_output=True, text=True)
                print(r.stdout + r.stderr)
                raise SystemExit(r.returncode)
                """.trimIndent()
            )
            assertEquals("Debug offline mode must succeed:\n$oDebug", 0, cDebug)
            val pendingAfterDebug = pendingFile.readText(StandardCharsets.UTF_8)
            assertTrue(pendingAfterDebug.contains("brand_new"))
            assertTrue(pendingAfterDebug.contains("debug_fallback_synced_sha256"))
            assertTrue(File(resDir, "values-de/strings_sample.xml").readText(StandardCharsets.UTF_8).contains("Brand new text"))
        } finally {
            server.stop(0)
            serverExecutor.shutdownNow()
        }
    }

    @Test
    fun repoState_localesConfig_appLocaleController_andCodeLanguageLtr() {
        val root = repoRoot()
        val resDir = File(root, "app/src/main/res")
        val localeDirs = resDir.listFiles { f -> f.isDirectory && f.name.startsWith("values-") }.orEmpty()
        assertEquals("Expected 60 generated values-* folders", 60, localeDirs.size)

        val expectedBaseFiles = File(resDir, "values")
            .listFiles { f -> f.isFile && f.name.startsWith("strings_") && f.name.endsWith(".xml") }
            ?.map { it.name }.orEmpty()
        assertTrue(expectedBaseFiles.isNotEmpty())
        for (dir in localeDirs) {
            for (name in expectedBaseFiles) {
                assertTrue("Missing ${dir.name}/$name", File(dir, name).isFile)
            }
        }

        val localesConfig = File(resDir, "xml/locales_config.xml")
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(localesConfig)
        val nodes = doc.getElementsByTagName("locale")
        val configuredTags = (0 until nodes.length)
            .map { (nodes.item(it) as Element).getAttribute("android:name") }
            .toSet()
        for (required in listOf("en", "ar", "fa", "he", "ur", "id", "nb", "fil", "tl", "zh-CN", "zh-TW", "ja", "ko", "ru", "hi")) {
            assertTrue("locales_config.xml missing '$required'", required in configuredTags)
        }

        val pendingText = File(root, "tools/i18n/pending_translations.json").readText(StandardCharsets.UTF_8).trim()
        assertTrue(
            "pending_translations.json must be '{}' or contain debug_fallback_synced_sha256",
            pendingText == "{}" || pendingText.contains("debug_fallback_synced_sha256")
        )

        val options = AppLocaleController.availableOptions(includeDebugPseudolocales = false)
        assertEquals(61, options.size) // System Default + en + 58 ML Kit languages (zh split into CN/TW)
        val byTag = options.associateBy { it.tag }
        assertEquals(UiText.DynamicString("简体中文"), byTag["zh-CN"]?.label)
        assertEquals(UiText.DynamicString("繁體中文"), byTag["zh-TW"]?.label)
        assertEquals(UiText.DynamicString("العربية"), byTag["ar"]?.label)
        assertEquals(true, byTag["ar"]?.isRtl)
        assertEquals(true, byTag["fa"]?.isRtl)
        assertEquals(true, byTag["he"]?.isRtl)
        assertEquals(true, byTag["ur"]?.isRtl)
        assertEquals(false, byTag["en"]?.isRtl)

        assertEquals("he", AppLocaleController.resolveSelectedOptionTag("iw", options))
        assertEquals("id", AppLocaleController.resolveSelectedOptionTag("in", options))
        assertEquals("nb", AppLocaleController.resolveSelectedOptionTag("no", options))
        assertEquals("fil", AppLocaleController.resolveSelectedOptionTag("tl", options))
        assertEquals("zh-CN", AppLocaleController.resolveSelectedOptionTag("zh-Hans-CN", options))
        assertEquals("zh-TW", AppLocaleController.resolveSelectedOptionTag("zh-Hant-TW", options))

        assertTrue(AppLocaleController.filterOptions(options, "简体", Locale.US).any { it.tag == "zh-CN" })
        assertTrue(AppLocaleController.filterOptions(options, "hebrew", Locale.US).any { it.tag == "he" })
        assertTrue(AppLocaleController.filterOptions(options, "iw", Locale.US).any { it.tag == "he" })
        assertTrue(AppLocaleController.filterOptions(options, "العربية", Locale.US).any { it.tag == "ar" })

        assertFalse(CodeLanguage.PLAIN.isCodeMode)
        assertFalse(CodeLanguage.MARKDOWN.isCodeMode)
        assertTrue(CodeLanguage.KOTLIN_JAVA.isCodeMode)
        assertTrue(CodeLanguage.JSON.isCodeMode)
        assertTrue(CodeLanguage.XML_HTML.isCodeMode)
        assertTrue(CodeLanguage.PYTHON.isCodeMode)
        assertTrue(CodeLanguage.SHELL.isCodeMode)
        assertTrue(CodeLanguage.INI_YAML.isCodeMode)
        assertTrue(CodeLanguage.LOG.isCodeMode)
    }
}
