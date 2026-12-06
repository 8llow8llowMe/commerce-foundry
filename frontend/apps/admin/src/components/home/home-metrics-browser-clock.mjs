import { mock } from 'node:test';

// Standalone Next only. Date is fixed while request deadlines and I/O timers run normally.
mock.timers.enable({ apis: ['Date'], now: Date.parse(process.env.CF_HOME_METRICS_NOW) });
