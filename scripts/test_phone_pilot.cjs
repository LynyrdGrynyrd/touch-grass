// Optional offline browser check. Requires Playwright and Chromium on the host.
// From the repository root, run node scripts/test_phone_pilot.cjs
const assert = require("node:assert/strict");
const { chromium } = require("playwright");
const fs = require("node:fs");
(async () => {
  const b = await chromium.launch({
    executablePath: process.env.CHROMIUM_BIN,
    args: ["--disable-background-networking", "--no-first-run"],
  });
  try {
    const page = await b.newPage({
      viewport: { width: 375, height: 820 },
      offline: true,
      acceptDownloads: true,
    });
    const errors = [];
    page.on("pageerror", (e) => errors.push(String(e)));
    page.on("request", (r) => {
      if (r.url().startsWith("http")) errors.push(r.url());
    });
    const source = fs.readFileSync("docs/phone-pilot.html", "utf8");
    await page.setContent(source);
    const field = (k) => page.locator("#" + k);
    const val = (k) => field(k).textContent();
    const select = (id, v) => field(id).selectOption(String(v));
    const tap = (id, v) => field(id).getByText(v, { exact: true }).click();
    const importFile = (data) =>
      field("file").setInputFiles({
        name: "test.json",
        mimeType: "application/json",
        buffer: Buffer.from(JSON.stringify(data)),
      });
    const waitFor = async (text) =>
      page.getByText(text, { exact: false }).first().waitFor({ timeout: 3000 });
    assert.equal(await val("cycles"), "0 / 60");
    assert.equal(await val("first"), "—");
    for (const width of [320, 375, 768, 1250]) {
      await page.setViewportSize({ width, height: 900 });
      assert(
        await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth),
        "Overflow at " + width,
      );
    }
    await field("build").fill("36");
    await tap("start", "Miss");
    await tap("start", "Match");
    await select("blocked", 1);
    await tap("stop", "Match");
    assert.equal(await val("cycles"), "0 / 60");
    await select("restored", 1);
    assert.equal(await val("cycles"), "1 / 60");
    assert.equal(await val("first"), "1 / 2");
    assert.equal(await val("retry"), "1");
    await field("next").click();
    await select("incident", 2);
    assert.match(await val("gate"), /Stop distribution/);

    // Round trip an incomplete run and make sure malformed input leaves it alone.
    const event = page.waitForEvent("download");
    await field("save").click();
    const file = await event;
    const run = JSON.parse(fs.readFileSync(await file.path(), "utf8"));
    assert.deepEqual(run.rows[0].start, [1, 0]);
    assert.equal(run.rows[1].incident, 2);
    await page.reload();
    await page.setContent(source);
    await importFile(run);
    await waitFor("Resumed build 36");
    assert.equal(await val("cycles"), "1 / 60");
    assert.match(await val("gate"), /cycle 2/);
    await importFile({ ...run, unknown: "invalid" });
    await waitFor("Invalid pilot file");
    assert.equal(await val("cycles"), "1 / 60");
    assert.match(await val("gate"), /cycle 2/);

    // Synthetic completions exercise denominators without creating field evidence.
    const all = structuredClone(run);
    all.checks.fill(1);
    all.rows.forEach((r, i) =>
      Object.assign(r, {
        start: [0],
        stop: [0],
        blocked: 1,
        restored: 1,
        incident: 0,
        response: String(10 + i),
        confirmed: "340",
      }),
    );
    await importFile(all);
    await waitFor("Resumed build 36");
    assert.equal(await val("first"), "120 / 120");
    assert.equal(await val("cycles"), "60 / 60");
    assert.match(await val("times"), /39.5 ms/);
    assert.match(await val("gate"), /complete/);
    const coldCounts = await page.evaluate(() =>
      phones.map(
        (_, id) => data.rows.slice(id * 20, id * 20 + 20).filter((_, i) => cold(i + id * 20)).length,
      ),
    );
    assert.deepEqual(coldCounts, [10, 10, 10]);
    await select("restored", 2);
    assert.match(await val("gate"), /Stop distribution/);
    await tap("stop", "Match");
    assert.match(await val("gate"), /Stop distribution/);
    await tap("stop", "Undo");
    await select("restored", 1);
    await tap("stop", "Undo");
    assert.equal(await val("cycles"), "59 / 60");
    await field("safetyTitle").click();
    await select("check7", 2);
    assert.match(await val("gate"), /Accessible feedback/);
    await field("userTitle").click();
    await select("user0", 1);
    await field("time0").fill("120");
    assert.match(await val("userTitle"), /1 unaided/);
    assert.deepEqual(errors, []);
    console.log(
      "PASS offline layout, first tap vs retry, access checks, export, resume, invalid input preservation, full run, balance, median, safety stop, first use",
    );
  } finally {
    await b.close();
  }
})().catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
