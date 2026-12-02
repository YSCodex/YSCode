// SPDX-License-Identifier: GPL-3.0-or-later
package com.example.tools

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.io.File

/**
 * Project doctor: one call finds syntax problems in the files an agent (or a user) just wrote, with path:line.
 * Safe and fast: it only parses files (no builds, no code execution, nothing is written inside the project).
 * Checks: JavaScript (node --check), JSON, inline <script> blocks in HTML, Python (ast), shell (sh -n).
 * A checker that is missing on the device is reported as "skipped", never as a pass.
 */
class CheckTool : Tool {
    override val name = "check"
    override val description = "Project doctor: finds syntax errors with file:line in JS, JSON, HTML inline scripts, Python and shell files. " +
        "Fast, read-only, no build. Run it after writing or editing code and fix every reported error. path = file or folder (default: whole project)."
    override val risk = Risk.READ
    override val schema: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("path") { put("type", "string"); put("description", "File or folder to check (default: project root)") }
        }
    }

    override suspend fun execute(args: JsonObject, ctx: ToolContext): ToolResult {
        val target = ctx.env.resolveProjectPath(args.str("path") ?: ".", ctx.projectDir)
        if (!target.exists()) return ToolResult.error("Path not found: ${target.path}")
        val out = run(target, ctx, timeoutMs = 90_000L) ?: return ToolResult.error("Check could not run (Linux environment not ready)")
        val errors = out.lines().count { it.startsWith("ERROR ") }
        return if (errors == 0) ToolResult.ok(out, summary = "clean") else ToolResult.error(out, summary = "$errors problem" + if (errors == 1) "" else "s")
    }

    companion object {
        private val quickExt = setOf("js", "mjs", "cjs", "json", "py", "html", "htm", "sh")

        /** For the agent loop: checks one file right after an edit. Returns the problem text, or null when clean or not checkable. */
        suspend fun quickCheck(file: File, ctx: ToolContext): String? {
            if (!file.isFile || file.extension.lowercase() !in quickExt) return null
            val out = run(file, ctx, timeoutMs = 20_000L) ?: return null
            return if (out.lines().any { it.startsWith("ERROR ") }) out else null
        }

        private suspend fun run(target: File, ctx: ToolContext, timeoutMs: Long): String? {
            val (cwd, arg) = if (target.isFile) (target.parentFile ?: ctx.projectDir) to target.name else target to "."
            val cmd = "cat > /tmp/ys_html.js <<'YSEOF'\n$HTML_JS\nYSEOF\n" +
                "cat > /tmp/ys_check.sh <<'YSEOF'\n$CHECK_SH\nYSEOF\n" +
                "sh /tmp/ys_check.sh '" + arg.replace("'", "'\\''") + "'"
            val res = runCatching {
                ctx.runner.exec(command = cmd, cwd = cwd, extraEnv = ctx.customEnvVars, timeoutMs = timeoutMs, mirrorToAgentTerminal = false)
            }.getOrNull() ?: return null
            val text = res.stdout.trim()
            if (text.isBlank()) return if (res.timedOut) "Check timed out" else null
            return text.take(6_000)
        }

        // Extracts inline <script> blocks from an HTML file and syntax-checks them; reports the line inside the HTML file.
        private val HTML_JS = """
const fs = require('fs'), vm = require('vm');
const f = process.argv[2];
const h = fs.readFileSync(f, 'utf8');
const re = /<script\b([^>]*)>([\s\S]*?)<\/script>/gi;
let m, bad = 0;
while ((m = re.exec(h))) {
  const attrs = m[1];
  if (/\bsrc\s*=/i.test(attrs)) continue;
  const t = /\btype\s*=\s*["']?([^"'\s>]+)/i.exec(attrs);
  if (t && !/^(text|application)\/(x-)?(javascript|ecmascript)${'$'}/i.test(t[1])) continue;
  const startLine = h.slice(0, m.index + m[0].indexOf('>') + 1).split('\n').length;
  try { new vm.Script(m[2], { filename: f }); }
  catch (e) {
    const mm = /:(\d+)\n/.exec(String(e.stack));
    const line = mm ? startLine + parseInt(mm[1], 10) - 1 : startLine;
    console.log('ERROR ' + f + ':' + line + '  ' + e.message);
    bad++;
  }
}
process.exit(bad ? 1 : 0);
""".trimIndent()

        private val CHECK_SH = """
T="${'$'}1"
if [ -f "${'$'}T" ]; then FILES="${'$'}T"; else
FILES=${'$'}(find "${'$'}T" -type f \( -name '*.js' -o -name '*.mjs' -o -name '*.cjs' -o -name '*.json' -o -name '*.py' -o -name '*.html' -o -name '*.htm' -o -name '*.sh' \) -not -path '*/node_modules/*' -not -path '*/.git/*' -not -path '*/build/*' -not -path '*/dist/*' -not -path '*/.gradle/*' -not -path '*/screenshots/*' 2>/dev/null | head -300)
fi
HAS_NODE=0; command -v node >/dev/null 2>&1 && HAS_NODE=1
HAS_PY=0; command -v python3 >/dev/null 2>&1 && HAS_PY=1
N=0; BAD=0; SKIP=""
for f in ${'$'}FILES; do
  case "${'$'}f" in
    *.js|*.mjs|*.cjs)
      if [ ${'$'}HAS_NODE = 1 ]; then N=${'$'}((N+1)); R=${'$'}(node --check "${'$'}f" 2>&1 | head -6); [ -n "${'$'}R" ] && { echo "ERROR ${'$'}f"; echo "${'$'}R" | sed 's/^/    /'; BAD=${'$'}((BAD+1)); }
      else case "${'$'}SKIP" in *js*) ;; *) SKIP="${'$'}SKIP js(node missing)";; esac; fi ;;
    *.json)
      if [ ${'$'}HAS_NODE = 1 ]; then N=${'$'}((N+1)); R=${'$'}(node -e 'JSON.parse(require("fs").readFileSync(process.argv[1],"utf8"))' "${'$'}f" 2>&1 | grep -m1 -i 'error'); [ -n "${'$'}R" ] && { echo "ERROR ${'$'}f  ${'$'}R"; BAD=${'$'}((BAD+1)); }
      elif [ ${'$'}HAS_PY = 1 ]; then N=${'$'}((N+1)); R=${'$'}(python3 -c 'import json,sys;json.load(open(sys.argv[1],encoding="utf-8"))' "${'$'}f" 2>&1 | tail -1); [ -n "${'$'}R" ] && { echo "ERROR ${'$'}f  ${'$'}R"; BAD=${'$'}((BAD+1)); }
      else case "${'$'}SKIP" in *json*) ;; *) SKIP="${'$'}SKIP json(node/python missing)";; esac; fi ;;
    *.html|*.htm)
      if [ ${'$'}HAS_NODE = 1 ]; then N=${'$'}((N+1)); R=${'$'}(node /tmp/ys_html.js "${'$'}f" 2>&1 | head -6); [ -n "${'$'}R" ] && { echo "${'$'}R"; BAD=${'$'}((BAD+1)); }
      else case "${'$'}SKIP" in *html*) ;; *) SKIP="${'$'}SKIP html(node missing)";; esac; fi ;;
    *.py)
      if [ ${'$'}HAS_PY = 1 ]; then N=${'$'}((N+1)); R=${'$'}(python3 -c 'import ast,sys;ast.parse(open(sys.argv[1],encoding="utf-8").read(),sys.argv[1])' "${'$'}f" 2>&1 | tail -4); [ -n "${'$'}R" ] && { echo "ERROR ${'$'}f"; echo "${'$'}R" | sed 's/^/    /'; BAD=${'$'}((BAD+1)); }
      else case "${'$'}SKIP" in *py*) ;; *) SKIP="${'$'}SKIP py(python3 missing)";; esac; fi ;;
    *.sh)
      N=${'$'}((N+1)); R=${'$'}(sh -n "${'$'}f" 2>&1 | head -4); [ -n "${'$'}R" ] && { echo "ERROR ${'$'}f"; echo "${'$'}R" | sed 's/^/    /'; BAD=${'$'}((BAD+1)); } ;;
  esac
done
echo "Checked ${'$'}N file(s): ${'$'}BAD with problems."
[ -n "${'$'}SKIP" ] && echo "Skipped (checker not installed):${'$'}SKIP. Install with: apk add nodejs python3"
exit 0
""".trimIndent()
    }
}
