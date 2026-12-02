import test from 'node:test';
import assert from 'node:assert/strict';
import {
  formatBytes,
  formatDuration,
  parseParamList,
  serializeToCsv,
  coerceCellInput,
  extractExplainTarget,
} from './studio-utils';

test('formatBytes scales deterministically', () => {
  assert.equal(formatBytes(512), '512 B');
  assert.equal(formatBytes(4096), '4.0 KB');
  assert.equal(formatBytes(2 * 1024 * 1024), '2.0 MB');
});

test('formatDuration switches from ms to seconds cleanly', () => {
  assert.equal(formatDuration(12.345), '12.35 ms');
  assert.equal(formatDuration(1500), '1.50 s');
});

test('parseParamList validates JSON arrays', () => {
  assert.deepEqual(parseParamList(''), []);
  assert.deepEqual(parseParamList('[42, "hello", true]'), [42, 'hello', true]);
  assert.throws(() => parseParamList('{"id":1}'));
});

test('serializeToCsv escapes quotes and commas', () => {
  const csv = serializeToCsv(
    [{ name: 'id' }, { name: 'note' }],
    [
      [1, 'plain'],
      [2, 'hello, "world"'],
    ],
  );
  assert.equal(csv, 'id,note\n1,plain\n2,"hello, ""world"""');
});

test('coerceCellInput validates typed row values', () => {
  assert.equal(coerceCellInput('42', 'BIGINT'), 42);
  assert.equal(coerceCellInput('true', 'BOOLEAN'), true);
  assert.equal(coerceCellInput('3.14', 'DOUBLE'), 3.14);
  assert.throws(() => coerceCellInput('abc', 'INT'));
});

test('extractExplainTarget isolates trailing SELECT from multi-statement scripts', () => {
  const script = `CREATE TABLE t (id INT);
INSERT INTO t VALUES (1);
SELECT * FROM t WHERE note = 'a;b';`;
  assert.equal(extractExplainTarget(script), "EXPLAIN SELECT * FROM t WHERE note = 'a;b'");
  assert.equal(extractExplainTarget('EXPLAIN SELECT 1;'), 'EXPLAIN SELECT 1');
});

