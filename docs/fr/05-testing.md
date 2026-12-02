# Tests

Chaque branche à partir de `feature/timesheet-import` livre les trois couches de tests
avant l'ouverture de sa Pull Request. Aucune branche n'est considérée terminée avec
seulement des tests unitaires.

---

## Stratégie à trois couches

| Couche | Outil | Ce qu'elle vérifie | Emplacement |
|---|---|---|---|
| Unitaire | JUnit 5 + Mockito | Logique pure sans base de données ni contexte Batch : calcul brut/net des bulletins, règles de validation des lignes CSV, détection du seuil d'anomalie | `src/test/.../unit/` |
| Intégration | `@SpringBatchTest` + Testcontainers | Steps individuels en isolation via `JobLauncherTestUtils.launchStep(...)` : comportement de skip réel, persistance réelle, contraintes de repository | `src/test/.../integration/` |
| E2E | `@SpringBootTest` + `@SpringBatchTest` | Exécutions complètes de `monthlyPayrollJob` : chemin nominal, chemin anomalie, sémantique de redémarrage | `src/test/.../e2e/` |

`mvn verify` exécute les trois couches et doit passer en local avant de considérer une
tâche terminée.

---

## Tests unitaires

Les tests unitaires vérifient la logique pure avec des dépendances mockées, sans contexte
Spring.

```java
@Test
void _01_ShouldComputeGrossPayWithOvertimeMultiplier_WhenHoursExceed160() {
    // 200h * 45,00 : 160h normales + 40h à 1,5x
    BigDecimal result = payslipItemProcessor.computeGrossPay(
        new BigDecimal("200"), new BigDecimal("45.00"));
    BigDecimal expected = new BigDecimal("160").multiply(new BigDecimal("45.00"))
            .add(new BigDecimal("40").multiply(new BigDecimal("67.50")));
    assertThat(result).isEqualByComparingTo(expected);
}
```

Mockito mocke `EmployeeRepository` pour les tests du processor, sans base de données :

```java
when(employeeRepository.findByEmail("alice@example.com"))
    .thenReturn(Optional.of(employee));
```

---

## Tests d'intégration

Les tests d'intégration utilisent `@SpringBatchTest` et une vraie base de données
PostgreSQL démarrée par Testcontainers. Ils vérifient les steps individuels en isolation.

```java
@SpringBootTest
@SpringBatchTest
@Testcontainers
class ImportTimesheetsIntegrationTest {

    @Autowired
    private JobLauncherTestUtils jobLauncherTestUtils;

    @Test
    void _01_ShouldSkipInvalidRow_WhenHoursExceed24() {
        JobParameters params = new JobParametersBuilder()
            .addLong("payrollRunId", payrollRun.getId())
            .addString("period", "2026-01")
            .toJobParameters();

        JobExecution execution = jobLauncherTestUtils.launchStep("importTimesheets", params);

        assertThat(execution.getStatus()).isEqualTo(BatchStatus.COMPLETED);
        assertThat(rejectedTimesheetEntryRepository.count()).isEqualTo(1L);
    }
}
```

`@SpringBatchTest` enregistre automatiquement `StepScopeTestExecutionListener` et
`JobScopeTestExecutionListener`, ce qui permet aux beans `@StepScope` comme
`ExportPayrollSummaryTasklet` (qui lit les `JobParameters` via liaison tardive) de
fonctionner correctement dans les contextes de test scoped au step.

---

## Tests E2E

Les tests E2E lancent le job complet via `JobLauncherTestUtils.launchJob(params)` et
vérifient le flux de bout en bout contre une vraie base de données.

```java
@Test
void _01_ShouldCompletePayrollRun_WhenNoAnomalies() throws Exception {
    JobParameters params = new JobParametersBuilder()
        .addLong("payrollRunId", payrollRun.getId())
        .addString("period", "2026-01")
        .toJobParameters();

    JobExecution execution = jobLauncherTestUtils.launchJob(params);

    assertThat(execution.getStatus()).isEqualTo(BatchStatus.COMPLETED);
    assertThat(payslipRepository.count()).isGreaterThan(0);
    assertThat(payrollRunRepository.findById(payrollRun.getId()))
        .hasValueSatisfying(run ->
            assertThat(run.getStatus()).isEqualTo(PayrollRunStatus.COMPLETED));
}
```

Le test du chemin anomalie initialise un employé avec des heures dépassant le seuil, lance
le job, vérifie que le cycle atterrit en `AWAITING_REVIEW` sans aucun bulletin écrit, puis
appelle l'endpoint de reprise et vérifie que `calculatePayslips` et `exportPayrollSummary`
s'exécutent et produisent le résultat attendu.

---

## Configuration Testcontainers

Tous les tests d'intégration et E2E partagent un seul conteneur PostgreSQL par classe de
test, démarré par Testcontainers via `@Container` et `@DynamicPropertySource` :

```java
@Container
static PostgreSQLContainer<?> postgres =
    new PostgreSQLContainer<>("postgres:16")
        .withDatabaseName("spring_batch_db")
        .withUsername("spring_batch_db")
        .withPassword("123456");

@DynamicPropertySource
static void configureProperties(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", postgres::getJdbcUrl);
    registry.add("spring.datasource.username", postgres::getUsername);
    registry.add("spring.datasource.password", postgres::getPassword);
}
```

Testcontainers est utilisé à la place d'une base H2 embarquée parce que le schéma de
métadonnées et la sémantique des séquences de Spring Batch sont spécifiques à PostgreSQL.
Tester contre H2 validerait un comportement de base de données différent.

---

## Convention de nommage des tests

Chaque méthode de test à toutes les couches utilise le pattern
`_NN_ShouldOutcome_WhenCondition` :

```java
void _01_ShouldFlagEmployeeForReview_WhenHoursExceedAnomalyThreshold() { ... }
void _02_ShouldProceedToCalculation_WhenAllHoursAreWithinThreshold() { ... }
```

`NN` est un numéro de séquence à deux chiffres avec zéro initial, recommençant à `_01_`
dans chaque classe. JUnit ne force pas l'ordre d'exécution sur cette base, c'est une
convention maintenue manuellement. Ce pattern s'applique aux méthodes de test uniquement,
pas aux méthodes `@BeforeEach` ou `@AfterEach`.
