# Architecture

Ce document décrit la structure du projet, la stack technique, le schéma de base de
données, et les composants d'infrastructure partagés sur lesquels toutes les branches
s'appuient.

---

## Structure des packages

```
src/main/java/com/edgareldy/springbatchtutorial/
  config/           - Beans de configuration Spring (BatchConfig, OpenApiConfig, SchedulingConfig)
  entity/           - Entités JPA (Employee, TimesheetEntry, PayrollRun, Payslip, ...)
  repository/       - Repositories Spring Data JPA
  dto/
    common/         - ApiResponse<T>, PageResponse<T>
    batch/          - JobLaunchResponse, PayrollRunResponse, CreatePayrollRunRequest
    csv/            - TimesheetCsvRow, EmployeeHoursAggregate, PayrollSummaryRow
  service/          - Interfaces de service (PayrollRunService, PayrollJobLauncherService)
    impl/           - Implémentations des services
  controller/       - PayrollController (déclenchement, statut, reprise, liste)
  batch/
    PayrollJobConfig.java        - assemble tous les Steps dans monthlyPayrollJob + payrollFinalizeJob
    importstep/                  - TimesheetCsvItemReaderConfig, TimesheetItemProcessor, ...
    aggregationstep/             - AggregateHoursTasklet
    decision/                    - AnomalyReviewDecider
    reviewstep/                  - FlagForReviewTasklet
    calculationstep/             - EmployeeHoursItemReader, PayslipItemProcessor, ...
    exportstep/                  - ExportPayrollSummaryTasklet
    partition/                   - EmployeePartitioner
  exception/        - ResourceNotFoundException, BusinessRuleException, GlobalExceptionHandler
```

---

## BatchConfig

`BatchConfig` étend `JdbcDefaultBatchConfiguration` et fixe le `JobRepository` et le
`PlatformTransactionManager` sur le même `DataSource` PostgreSQL que le schéma métier.
Cela garantit que les deux schémas (métier et `BATCH_JOB_EXECUTION`/`BATCH_STEP_EXECUTION`)
résident toujours dans la même base de données.

```java
@Configuration
public class BatchConfig extends JdbcDefaultBatchConfiguration {

    private final DataSource dataSource;

    public BatchConfig(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    @Override
    protected DataSource getDataSource() { return dataSource; }

    @Override
    protected PlatformTransactionManager getTransactionManager() {
        return new JdbcTransactionManager(dataSource);
    }
}
```

L'auto-configuration de Spring Boot utiliserait par défaut un `JobRepository` en mémoire
si aucune source de données n'est fournie explicitement. Un store en mémoire perdrait tout
l'historique des jobs au redémarrage, ce qui est inacceptable pour un système de paie.

---

## Schéma de base de données

Flyway gère deux scripts de migration :

**V1 - Schéma métier** (5 tables + données de seed des employés) :

```
employees (id, first_name, last_name, email, department, hourly_rate, bank_account)
timesheet_entries (id, employee_id, work_date, hours_worked, source_file, imported_at)
payroll_runs (id, period_month, period_year, status, started_at, completed_at)
payslips (id, payroll_run_id, employee_id, total_hours, gross_pay, deductions, net_pay, generated_at)
rejected_timesheet_entries (id, raw_line, reason, payroll_run_id)
```

**V2 - Schéma de métadonnées Spring Batch** : le DDL PostgreSQL officiel fourni par Spring
Batch (`BATCH_JOB_EXECUTION`, `BATCH_STEP_EXECUTION`, `BATCH_JOB_EXECUTION_PARAMS`, ...).

Hibernate est configuré sur `ddl-auto: validate` dans chaque profil. Il vérifie que le
schéma correspond au modèle d'entités au démarrage, sans jamais créer ni modifier des
tables. Flyway est la source de vérité unique pour les changements de schéma.

---

## Enveloppe ApiResponse

Toute réponse (succès ou erreur) est encapsulée dans `ApiResponse<T>` :

```java
public record ApiResponse<T>(
    boolean success,
    String message,
    T data,
    Instant timestamp
) {
    public static <T> ApiResponse<T> success(T data, String message) {
        return new ApiResponse<>(true, message, data, Instant.now());
    }

    public static <T> ApiResponse<T> error(String message) {
        return new ApiResponse<>(false, message, null, Instant.now());
    }
}
```

Les réponses de liste paginée utilisent `ApiResponse<PageResponse<T>>` comme enveloppe, où
`PageResponse` porte `content`, `page`, `size`, `totalElements` et `totalPages`. Les
endpoints de déclenchement de job retournent `ApiResponse<JobLaunchResponse>` (id
d'exécution, statut initial) ou `ApiResponse<PayrollRunResponse>` (état métier du
`PayrollRun`).

---

## GlobalExceptionHandler

`@RestControllerAdvice` avec une méthode `@ExceptionHandler` par type d'exception. Chaque
gestionnaire retourne `ResponseEntity<ApiResponse<ErrorResponse>>` avec `success = false`.

| Exception | Statut HTTP |
|---|---|
| `ResourceNotFoundException` | 404 |
| `MethodArgumentNotValidException` | 400 (avec détail par champ dans `fieldErrors`) |
| `BusinessRuleException` | 422 |
| `Exception` (catch-all) | 500 |

`ErrorResponse` porte `timestamp`, `status`, `error`, `message`, `path` et une liste
optionnelle `fieldErrors`.

---

## Modèle à deux statuts

`PayrollRun.status` (métier) et `JobExecution.status` (technique Spring Batch) sont
toujours maintenus strictement distincts. Le code ne les confond jamais, et les réponses
API n'exposent jamais les valeurs brutes de `JobExecution.status` en tant qu'état métier.

| `PayrollRun.status` | Signification |
|---|---|
| `STARTED` | Job lancé, traitement en cours |
| `AWAITING_REVIEW` | Anomalie détectée, cycle en attente de revue humaine |
| `COMPLETED` | Export terminé avec succès |
| `FAILED` | Échec technique du job |

`JobExecution.status` reflète le résultat technique (COMPLETED, FAILED, STARTED) et n'est
consulté qu'en interne, jamais surfacé aux appelants comme état métier.
