import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

const advisorPath = 'app/src/main/java/com/platinelab/controller/StickCalibrationOptimizationAdvisor.kt';
const activityPath = 'app/src/main/java/com/platinelab/controller/MainActivity.kt';

test('every optimization advisor finding has an Arabic UI label', () => {
  const advisor = readFileSync(advisorPath, 'utf8');
  const activity = readFileSync(activityPath, 'utf8');

  const findingCodes = new Set(
    [...advisor.matchAll(/StickOptimizationFinding\(\s*"([A-Z0-9_]+)"/g)]
      .map(match => match[1])
  );
  const labelsBlock = activity.match(/const findingLabels = \{([\s\S]*?)\n\s*\};/);
  assert.ok(labelsBlock, 'MainActivity must define the findingLabels map');

  const labeledCodes = new Set(
    [...labelsBlock[1].matchAll(/^\s*([A-Z][A-Z0-9_]*)\s*:/gm)]
      .map(match => match[1])
  );

  assert.ok(findingCodes.size > 0, 'Advisor finding codes must be discovered');
  const missing = [...findingCodes].filter(code => !labeledCodes.has(code)).sort();
  assert.deepEqual(missing, [], 'Every advisor finding must have a user-facing Arabic label');
  const orderingBlock = activity.match(/const priorityOrder = \{[\s\S]*?\.map\(entry => entry\.finding\);/);
  assert.ok(orderingBlock, 'MainActivity must sort findings by priority before rendering');
  const orderFindings = new Function('findings', `${orderingBlock[0]}\nreturn orderedFindings;`);
  const ordered = orderFindings([
    { code: 'info-first', priority: 'INFO' },
    { code: 'review-first', priority: 'REVIEW' },
    { code: 'action-first', priority: 'ACTION' },
    { code: 'review-second', priority: 'REVIEW' },
    { code: 'unknown-last', priority: 'UNRECOGNIZED' }
  ]);
  assert.deepEqual(
    ordered.map(finding => finding.code),
    ['action-first', 'review-first', 'review-second', 'info-first', 'unknown-last'],
    'Findings must be ordered ACTION, REVIEW, INFO, unknown, while preserving order within each priority'
  );
  assert.match(activity, /for \(const finding of orderedFindings\)/, 'The UI must render findings in priority order');
});
