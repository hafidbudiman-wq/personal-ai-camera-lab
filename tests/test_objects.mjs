// node tests/test_objects.mjs
import assert from "node:assert/strict";
import { NAMES, FILTERS, count, plausible, Presence } from "../camlab/static/objects.js";

assert.equal(Object.keys(NAMES).length, 80);
for (const list of Object.values(FILTERS)) for (const l of list || []) assert.ok(NAMES[l], l);
assert.deepEqual(count(["cup", "person", "person"]), [["person", 2], ["cup", 1]]);

assert.ok(!plausible({ width: 95, height: 95 }, 0.48, 100, 100));
assert.ok(plausible({ width: 95, height: 95 }, 0.8, 100, 100));
assert.ok(plausible({ width: 40, height: 50 }, 0.46, 100, 100));

const p = new Presence();
assert.deepEqual(p.update(["cat"], 0).appeared, []);
assert.deepEqual(p.update([], 100).gone, []); // kedip satu frame: bukan kejadian
assert.deepEqual(p.update(["cat"], 200).appeared, []);
assert.deepEqual(p.update(["cat"], 300).appeared, []);
assert.deepEqual(p.update(["cat"], 400).appeared, ["cat"]);
assert.deepEqual(p.update(["cat"], 500).appeared, []);
assert.deepEqual(p.update([], 1500).gone, []); // hilang sebentar
assert.deepEqual(p.update(["cat"], 2000).appeared, []);
assert.deepEqual(p.update([], 5100).gone, ["cat"]);
console.log("ok objects");
