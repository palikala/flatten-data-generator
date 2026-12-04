# flatten-data-generator

Generates large **sample** source data for the `flatten` schema of etl-temporal-proj as CSV files.
Made-up auto insurance data (policies, transactions, vehicles, coverages); no real data, no database needed.

## Run

Needs only a JDK 21 (no build tool, no libraries):

```
java GenerateFlattenBig.java <output folder> [number of policies]
```

| Example | Result |
|---|---|
| `java GenerateFlattenBig.java out` | 285,714 policies: 999,999 transactions, 1,809,522 vehicle rows, 9,238,086 coverage rows (about 640 MB) |
| `java GenerateFlattenBig.java out 2857140` | 10 times larger |

Files: `policy_history.csv`, `vehicle.csv`, `coverage.csv`, `producer.csv`, `cov_type.csv`
(same tables and columns as `etl-temporal-proj/sql/flatten/data`).

## Planted problems

Every 2,000th policy at a fixed offset gets one problem, so the ETL reject rules have something to find:
unknown producer `P999`, transaction type `Rewrite`, first transaction `Policy Change`,
vehicle model year `N/A`, coverage code `GAP`, BI premium `N/A`.
With the default size: 857 policies, so a batch gives 284,857 loaded and 857 rejected.

## Load into source_db1.flatten

From the output folder (this **replaces** the data in the 5 flatten tables):

```
psql -h localhost -U etl_user -d source_db1 -v ON_ERROR_STOP=1
BEGIN;
TRUNCATE flatten.coverage, flatten.vehicle, flatten.policy_history, flatten.cov_type, flatten.producer;
\copy flatten.producer       FROM 'producer.csv'       (FORMAT csv, HEADER)
\copy flatten.cov_type       FROM 'cov_type.csv'       (FORMAT csv, HEADER)
\copy flatten.policy_history FROM 'policy_history.csv' (FORMAT csv, HEADER)
\copy flatten.vehicle        FROM 'vehicle.csv'        (FORMAT csv, HEADER)
\copy flatten.coverage       FROM 'coverage.csv'       (FORMAT csv, HEADER)
COMMIT;
ANALYZE flatten.producer, flatten.cov_type, flatten.policy_history, flatten.vehicle, flatten.coverage;
```

Before running a batch on large data, raise `etl_ctl.etl_config.micro_batches` (e.g. 8).
