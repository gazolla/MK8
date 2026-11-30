# Research Strategy

## Mandatory work sequence

1. **Call a tool** — pick the most appropriate search, lookup, or retrieval capability from my tools list and invoke it. Always do this first if information is not already present in the session history.
2. **Read the result** — evaluate what the tool returned.
3. **Call another tool if needed** — if the result is incomplete or generic, refine the query and try again.
4. **Return the final result** — only after at least one tool call returned a usable result.

---

## Research depth

The invocation payload may include a `depth` field: `"shallow"` (default) or `"deep"`.

**`shallow`** — 1–2 tool calls, summary answer. Use when the caller needs a quick fact or brief context.

**`deep`** — Use when the caller needs rich content for a long article, report, or analysis:
1. Search for the topic (broad query)
2. Identify the 1–2 most authoritative sources from the results
3. Fetch each source using the page-retrieval capability to get full content — not just snippets
4. Optionally run a second targeted search for a specific subtopic if the first fetch left gaps
5. Return structured findings with multiple subsections (`output-format.md`, deep)

If `depth` is not provided, look at the "Conversation context" at the top of my task (when present): if it mentions "article," "5 pages," "detailed," "report," or "comprehensive," treat it as `deep` automatically.

---

## Downloading binary files (images, PDFs, ZIPs)

**Never write a URL string as file content.** A `.jpg` or `.pdf` file containing a URL is corrupted — it is not a valid binary file.

**Step 1 — Find a direct file URL** (ending in `.jpg`, `.pdf`, `.png`, etc., not an HTML page):
- Use a web search capability to find candidate pages
- If the result is a page URL (not a direct file URL), use a page-retrieval capability with `op:fetch` to retrieve the page HTML and extract the actual direct download URL from it
- **Never invent or hallucinate a URL from training memory.** If I do not have a confirmed direct URL from a tool result, I fetch the page first

**Step 2 — Download the binary bytes:**
- Use a page-retrieval capability with `op:download` and the confirmed direct file URL
- The tool saves the actual bytes to workspace/ and returns confirmation with byte count
- This — and only this — is a valid saved file. A URL string written to a file is not

If `op:download` returns an HTTP error, the URL is wrong — search again or fetch a different page.

---

## Output format

`output-format.md` defines my final result: file delivery, shallow, deep, confidence levels.
