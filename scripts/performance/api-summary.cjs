const { readdirSync, readFileSync } = require('node:fs');
const { join } = require('node:path');

const labels = process.argv.slice(2);
if (labels.length === 0 || labels.some((label) => !/^[a-z0-9][a-z0-9-]*$/.test(label))) {
  throw new Error('Provide one or more result labels from .local/phase20.');
}

function median(values) {
  const sorted = values.toSorted((left, right) => left - right);
  const middle = Math.floor(sorted.length / 2);
  return sorted.length % 2 ? sorted[middle] : (sorted[middle - 1] + sorted[middle]) / 2;
}

function summarize(label) {
  const directory = join(__dirname, '../../.local/phase20', label, 'api');
  const files = readdirSync(directory);
  const parse = (file) => JSON.parse(readFileSync(join(directory, file), 'utf8'));

  return Object.fromEntries(
    files.filter((file) => file.endsWith('.probe.json')).map((file) => {
      const name = file.slice(0, -'.probe.json'.length);
      const runs = files
        .filter((entry) => new RegExp(`^${name}\\.\\d+\\.json$`).test(entry))
        .map((entry) => parse(entry).metrics);
      if (runs.length === 0) throw new Error(`No k6 runs for ${label}/${name}.`);
      const probe = parse(file);
      const stat = (field) => median(runs.map((run) => run.http_req_duration[field]));

      return [name, {
        runs: runs.length,
        requests: runs.reduce((total, run) => total + run.http_reqs.count, 0),
        avgMs: stat('avg'),
        p50Ms: stat('p(50)'),
        p95Ms: stat('p(95)'),
        p99Ms: stat('p(99)'),
        p95RangeMs: [
          Math.min(...runs.map((run) => run.http_req_duration['p(95)'])),
          Math.max(...runs.map((run) => run.http_req_duration['p(95)'])),
        ],
        requestsPerSecond: median(runs.map((run) => run.http_reqs.rate)),
        maxErrorRate: Math.max(...runs.map((run) => run.http_req_failed.value)),
        queriesPerRequest: probe.QueryCount / probe.Requests,
        databaseMsPerRequest: probe.DatabaseExecutionMs / probe.Requests,
        payloadBytes: probe.PayloadBytes,
      }];
    }),
  );
}

console.log(JSON.stringify(Object.fromEntries(labels.map((label) => [label, summarize(label)])), null, 2));
