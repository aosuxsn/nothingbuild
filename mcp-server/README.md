# Cloud MCP Translation Server (Deploy ลิงก์ MCP สาธารณะฟรี)

โฟลเดอร์นี้คือ **MCP Server (Streamable HTTP JSON-RPC 2.0)** สำหรับสร้างลิงก์ `https://.../mcp` เพื่อนำไปวางในแอป **AI Screen Translator** ให้ผู้ใช้ที่ไม่มี API Key ใช้งานได้ทันที

> หมายเหตุ: ในตัวแอป Android มี **Built-in Free MCP Server (`http://127.0.0.1:8765/mcp`)** รันอัตโนมัติในเครื่องอยู่แล้วโดยไม่ต้อง Deploy อะไรเลย แต่หากคุณต้องการสร้าง **ลิงก์ HTTPS สาธารณะ** เพื่อแชร์ให้เพื่อนหรือซ่อน `OPENROUTER_API_KEY` ไว้ฝั่งเซิร์ฟเวอร์ สามารถ Deploy บน Cloudflare Workers ฟรีได้ใน 30 วินาที:

```bash
cd mcp-server
npx wrangler login
npx wrangler deploy
# (ไม่บังคับ) ใส่ OpenRouter Key ฝั่งเซิร์ฟเวอร์เพื่อให้ใช้ AI แปลธรรมชาติโดยไม่ต้องแจกคีย์ให้ผู้ใช้:
npx wrangler secret put OPENROUTER_API_KEY
```

หลัง Deploy เสร็จ จะได้ลิงก์เช่น:
`https://ai-screen-translator-mcp.<your-subdomain>.workers.dev/mcp`

นำลิงก์นี้ไปใส่ในแอปที่ **ตั้งค่า → การเชื่อมต่อ MCP → เพิ่ม MCP Server** ได้ทันทีครับ
