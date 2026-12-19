/**
 * Public Cloud MCP Translation Server for AI Screen Translator (Cloudflare Workers - Free Tier).
 * Deploy with `npx wrangler deploy` to get a permanent HTTPS MCP link:
 *   https://ai-screen-translator-mcp.<your-subdomain>.workers.dev/mcp
 *
 * Works with ZERO client API key! Optionally set `OPENROUTER_API_KEY` or `GEMINI_API_KEY`
 * as a Worker secret for natural AI translation, or leave unset to use the free keyless engine.
 */
export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    if (request.method === "OPTIONS") {
      return new Response(null, { status: 204, headers: corsHeaders() });
    }
    if (request.method === "GET" && (url.pathname === "/" || url.pathname === "/health")) {
      return jsonResponse({ status: "ok", protocol: "MCP 2025-03-26", endpoint: `${url.origin}/mcp` });
    }
    if (request.method !== "POST") {
      return jsonResponse({ error: "Use POST /mcp with JSON-RPC 2.0" }, 405);
    }

    const rpc = await request.json().catch(() => null);
    if (!rpc || rpc.jsonrpc !== "2.0") {
      return jsonResponse({ jsonrpc: "2.0", id: null, error: { code: -32700, message: "Invalid JSON-RPC" } }, 400);
    }

    const { id, method, params = {} } = rpc;
    if (method === "initialize") {
      return jsonResponse({
        jsonrpc: "2.0",
        id,
        result: {
          protocolVersion: "2025-03-26",
          capabilities: { tools: {}, resources: {} },
          serverInfo: { name: "AI-Screen-Translator-Cloud-MCP", version: "1.2.0" }
        }
      });
    }
    if (method === "notifications/initialized") {
      return new Response(null, { status: 202, headers: corsHeaders() });
    }
    if (method === "tools/list") {
      return jsonResponse({
        jsonrpc: "2.0",
        id,
        result: {
          tools: [
            {
              name: "translate_screen_text",
              description: "Translate screen OCR text into any target language without requiring client API keys",
              inputSchema: {
                type: "object",
                properties: {
                  text: { type: "string" },
                  source_language: { type: "string" },
                  target_language: { type: "string" },
                  style: { type: "string" }
                },
                required: ["text"]
              }
            }
          ]
        }
      });
    }
    if (method === "resources/list") {
      return jsonResponse({ jsonrpc: "2.0", id, result: { resources: [] } });
    }
    if (method === "tools/call") {
      const args = params.arguments || {};
      const text = String(args.text || "").trim();
      const sl = normalizeLang(args.source_language || "auto");
      const tl = normalizeLang(args.target_language || "th");
      const translated = await translateText(text, sl, tl, env);
      return jsonResponse({
        jsonrpc: "2.0",
        id,
        result: {
          isError: !translated,
          content: [{ type: "text", text: translated || "Translation unavailable" }]
        }
      });
    }

    return jsonResponse({ jsonrpc: "2.0", id, error: { code: -32601, message: `Method not found: ${method}` } });
  }
};

async function translateText(text, sl, tl, env) {
  if (!text) return "";
  // Optional server-side OpenRouter AI key (protects secret on server!)
  if (env && env.OPENROUTER_API_KEY) {
    try {
      const r = await fetch("https://openrouter.ai/api/v1/chat/completions", {
        method: "POST",
        headers: {
          "Authorization": `Bearer ${env.OPENROUTER_API_KEY}`,
          "Content-Type": "application/json",
          "HTTP-Referer": "https://aiscreentranslator.app",
          "X-Title": "AI Screen Translator MCP"
        },
        body: JSON.stringify({
          model: env.OPENROUTER_MODEL || "meta/muse-ember-1.1:free",
          temperature: 0.25,
          messages: [
            { role: "system", content: `Translate naturally into ${tl}. Preserve [#0], [#1] markers if present. Return only the translation.` },
            { role: "user", content: text }
          ]
        })
      });
      if (r.ok) {
        const d = await r.json();
        const out = d?.choices?.[0]?.message?.content?.replace(/<think>[\s\S]*?<\/think>/g, "").trim();
        if (out) return out;
      }
    } catch (_) {}
  }
  // Free keyless fallback (zero API key required!)
  const gtxUrl = `https://translate.googleapis.com/translate_a/single?client=gtx&sl=${encodeURIComponent(sl)}&tl=${encodeURIComponent(tl)}&dt=t&q=${encodeURIComponent(text)}`;
  const resp = await fetch(gtxUrl);
  if (!resp.ok) return null;
  const data = await resp.json();
  return Array.isArray(data?.[0]) ? data[0].map((s) => s?.[0] || "").join("").trim() : null;
}

function normalizeLang(code) {
  const c = String(code || "auto").toLowerCase();
  if (c === "zh-hans" || c === "zh-cn") return "zh-CN";
  if (c === "zh-hant" || c === "zh-tw") return "zh-TW";
  return c || "auto";
}

function corsHeaders() {
  return {
    "Access-Control-Allow-Origin": "*",
    "Access-Control-Allow-Methods": "GET, POST, OPTIONS",
    "Access-Control-Allow-Headers": "Content-Type, Authorization, Mcp-Session-Id",
    "Mcp-Session-Id": "cloud-mcp-v1"
  };
}

function jsonResponse(obj, status = 200) {
  return new Response(JSON.stringify(obj), {
    status,
    headers: { "Content-Type": "application/json; charset=utf-8", ...corsHeaders() }
  });
}
