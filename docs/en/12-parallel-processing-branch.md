# Branch: feature/parallel-processing

This bonus branch scales `calculatePayslips` to handle a large number of employees by
running it as a partitioned master/worker step. Each partition processes an independent
slice of the employee id space, and the slices run concurrently on a thread pool.

---

## What you will learn

- What partitioning is in Spring Batch, and when to use it
- How `Partitioner` splits the dataset into independent ranges
- How `PartitionStep` (master) fans out to worker steps
- Why this branch's partitioning is safe with concurrent database writes
- How to benchmark the difference between sequential and partitioned execution

---

## What is partitioning?

In a standard chunk-oriented step, all items are processed by a single thread sequentially.
For a small dataset (5 employees), this is fine. For a large dataset (10,000 employees),
the step takes much longer than it needs to, because the hardware can run multiple threads
simultaneously.

Partitioning solves this by dividing the dataset into N independent slices (partitions) and
running each slice as a separate worker step, in parallel. The master step coordinates the
workers; each worker processes its own slice and writes its results independently. No item
is ever processed by two workers: the partitions are non-overlapping by design.

An analogy: processing 10,000 payslips on one thread is like a single accountant doing
all 10,000 by hand. Partitioning is like handing each accountant a stack of 2,500 and
letting all four work at the same time.

---

## EmployeePartitioner

`EmployeePartitioner` splits the `employees` id space into up to `gridSize` contiguous,
non-overlapping id ranges:

```java
@Override
public Map<String, ExecutionContext> partition(int gridSize) {
    Long minId = employeeRepository.findMinId();
    Long maxId = employeeRepository.findMaxId();

    long targetRangeSize = (long) Math.ceil((maxId - minId + 1) / (double) gridSize);
    long start = minId;
    while (start <= maxId) {
        long end = Math.min(start + targetRangeSize - 1, maxId);
        partitions.put("partition" + partitionNumber, rangeContext(start, end));
        start = end + 1;
        partitionNumber++;
    }
    return partitions;
}
```

Each entry in the returned map is a `ExecutionContext` carrying `minId` and `maxId` for
that partition. Only two queries are issued: `findMinId()` and `findMaxId()`. The
partitioner never loads employee rows - it only establishes the id boundaries, so it stays
O(1) regardless of employee count.

`EmployeeHoursItemReader` reads these values back via
`@Value("#{stepExecutionContext['minId']}")` and filters the aggregation query to that
range. Each worker processes only its own slice.

---

## PartitionStep wiring

In `PayrollJobConfig`, `calculatePayslips` becomes a master/worker step:

```java
@Bean
public Step calculatePayslips(JobRepository jobRepository,
        EmployeePartitioner employeePartitioner,
        Step calculatePayslipsWorker,
        TaskExecutor payslipPartitionTaskExecutor) {
    return new StepBuilder("calculatePayslips", jobRepository)
        .partitioner("calculatePayslipsWorker", employeePartitioner)
        .step(calculatePayslipsWorker)
        .taskExecutor(payslipPartitionTaskExecutor)
        .gridSize(payslipPartitionGridSize)
        .build();
}
```

`calculatePayslipsWorker` is the existing chunk-oriented step (unchanged). It is wrapped by
the master `calculatePayslips` `PartitionStep`. Both `monthlyPayrollJob` and
`payrollFinalizeJob` already depend on a `Step` bean named `calculatePayslips` - since the
master step is published under the same name, neither job changes.

`payslipPartitionTaskExecutor` is a dedicated `ThreadPoolTaskExecutor` with pool size equal
to `gridSize` (default 4). It is separate from any executor Spring Boot might expose, so
this step's parallelism is explicit and not accidentally shared with other async work.

---

## Concurrent write safety

Each worker writes `Payslip` rows for a distinct set of employees (its partition's id range).
Partitions are non-overlapping by construction, so no two workers ever write a row for the
same employee in the same run. There is no shared mutable state between workers, no need
for synchronization, and no risk of conflicting writes on the same `Payslip` rows.

Each worker step runs in its own transaction. A failure in one worker does not roll back
the other workers' already-committed chunks.

---

## Benchmark

`CalculatePayslipsPartitioningBenchmark` is a one-off benchmark class in
`src/test/java/.../integration/`. It is deliberately named so Maven Surefire's default
pattern (`Test*`, `*Test`, `*Tests`, `*TestCase`) never picks it up, meaning it never runs
in `mvn verify` or CI. It is run on demand with:

```bash
mvn test -Dtest=CalculatePayslipsPartitioningBenchmark
```

The benchmark generates 10,000 employees and timesheets, runs `calculatePayslips` once
sequentially and once with 4 partitions, and prints wall-clock times. The documented
result for the default dataset shows a ~3x to 4x speedup with 4 partitions.

Wall-clock timing assertions are excluded from CI because they are flaky on shared CI
runners. The benchmark documents the performance characteristic; it is not a correctness test.

---

## Key files

| File | Purpose |
|---|---|
| `src/main/java/.../batch/partition/EmployeePartitioner.java` | Splits employee id space into ranges |
| `src/main/java/.../batch/PayrollJobConfig.java` | PartitionStep wiring + TaskExecutor |
| `src/test/java/.../integration/CalculatePayslipsPartitioningBenchmark.java` | On-demand performance benchmark |
