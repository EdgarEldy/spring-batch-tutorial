# Branche : feature/export-and-scheduling

Cette branche ajoute le dernier step de `monthlyPayrollJob` - l'export CSV - et les deux
mécanismes pour déclencher un cycle de paie : un endpoint REST pour les lancements à la
demande, et un déclencheur cron `@Scheduled` pour les exécutions mensuelles automatiques.

---

## Ce que vous allez apprendre

- Comment écrire un fichier CSV depuis un Tasklet en pilotant `FlatFileItemWriter` à la
  main
- Comment `@StepScope` et la liaison tardive (`@Value("#{jobParameters['key']}")`)
  fonctionnent dans un Tasklet
- Comment les `JobParameters` servent à nommer dynamiquement le fichier de sortie
- Comment `@Scheduled` s'intègre avec `JobLauncher` pour le déclenchement automatique
- Comment lister les cycles passés via un endpoint paginé

---

## Step 5 - exportPayrollSummary (Tasklet)

Ce step lit tous les bulletins du cycle courant (joints avec les données des employés),
les écrit dans un fichier CSV, et fait passer `PayrollRun.status` à `COMPLETED`.

C'est un Tasklet parce que les deux opérations - la requête et l'écriture du fichier -
sont des unités de travail uniques. Il n'y a pas d'élément naturel ici : la requête retourne
l'intégralité du résultat d'un coup, et le fichier est écrit en un seul bloc. Forcer cela
dans un step orienté chunk ajouterait l'indirection `ItemReader`/`ItemProcessor`/`ItemWriter`
sans aucun bénéfice.

`ExportPayrollSummaryTasklet` est déclaré `@StepScope` et reçoit deux paramètres via
liaison tardive :

```java
@Component
@StepScope
public class ExportPayrollSummaryTasklet implements Tasklet {

    public ExportPayrollSummaryTasklet(
            PayslipRepository payslipRepository,
            PayrollRunRepository payrollRunRepository,
            @Value("#{jobParameters['payrollRunId']}") Long payrollRunId,
            @Value("#{jobParameters['period']}") String period,
            @Value("${payroll.export.output-dir}") String outputDir) { ... }
}
```

`@StepScope` est obligatoire ici. `@Value("#{jobParameters['period']}")` se résout depuis
les `JobParameters` de l'exécution du step courant, qui ne sont disponibles qu'au moment
de l'exécution - pas au démarrage du contexte Spring. Si le bean était singleton, `period`
serait null au démarrage. Avec `@StepScope`, Spring crée une nouvelle instance du bean
pour chaque exécution de step, avec les paramètres de cette exécution déjà disponibles.

---

## FlatFileItemWriter piloté à la main

Dans le Tasklet, un `FlatFileItemWriter<PayrollSummaryRow>` est construit, ouvert, utilisé
pour une seule écriture, et fermé :

```java
FlatFileItemWriter<PayrollSummaryRow> writer = new FlatFileItemWriterBuilder<PayrollSummaryRow>()
    .name("payrollSummaryItemWriter")
    .resource(new FileSystemResource(summaryFile))
    .shouldDeleteIfExists(true)   // idempotent : écrase tout fichier d'une tentative précédente
    .headerCallback(out -> out.write(
        "employee_id,first_name,last_name,email,department,total_hours,gross_pay,deductions,net_pay"))
    .delimited()
    .delimiter(",")
    .fieldExtractor(row -> new Object[] { ... })
    .build();

writer.open(new ExecutionContext());
try {
    writer.write(new Chunk<>(summaryRows));
} finally {
    writer.close();
}
```

`shouldDeleteIfExists(true)` rend l'export idempotent : si une tentative précédente pour
la même période a laissé un fichier (ex. après un redémarrage), il est écrasé plutôt
qu'appendé ou génère une erreur.

Le fichier est nommé `payroll-summary-<period>.csv`, où `period` est la valeur du
`JobParameter`. Pour un cycle avec `period = "2026-01"`, la sortie est
`payroll-summary-2026-01.csv`.

Après une écriture réussie, le Tasklet positionne `PayrollRun.status = COMPLETED` et
estampille `completedAt`. C'est le seul endroit qui possède la transition vers `COMPLETED`.

---

## Déclencheur mensuel @Scheduled

`SchedulingConfig` active `@EnableScheduling`. Une méthode dans `PayrollJobLauncherServiceImpl`
(ou un bean scheduler dédié) est annotée `@Scheduled` :

```java
@Scheduled(cron = "0 0 3 1 * *")   // 3h00 le premier jour de chaque mois
public void scheduledMonthlyRun() {
    int previousMonth = LocalDate.now().minusMonths(1).getMonthValue();
    int year = LocalDate.now().minusMonths(1).getYear();
    payrollJobLauncherService.launch(previousMonth, year);
}
```

L'expression cron `0 0 3 1 * *` se déclenche à 03h00 le premier jour de chaque mois. À ce
moment, la période du mois précédent est connue et le job est lancé automatiquement pour
elle. C'est le chemin de production : le `POST /api/v1/payroll/runs` manuel existe pour les
lancements à la demande (réexécutions, tests) mais le cycle mensuel normal est automatisé.

---

## Liste paginée des cycles

`GET /api/v1/payroll/runs` retourne une liste paginée de `PayrollRun` via
`PayrollRunRepository`. Cela donne à un administrateur la visibilité sur l'historique des
cycles sans devoir interroger directement `BATCH_JOB_EXECUTION`. `PayrollRun` porte le
statut et les dates métier ; `BATCH_JOB_EXECUTION` porte le détail d'exécution technique.
L'endpoint n'expose que la vue métier.

---

## Fichiers clés

| Fichier | Rôle |
|---|---|
| `src/main/java/.../batch/exportstep/ExportPayrollSummaryTasklet.java` | Export CSV + transition COMPLETED |
| `src/main/java/.../config/SchedulingConfig.java` | @EnableScheduling |
| `src/main/java/.../service/impl/PayrollJobLauncherServiceImpl.java` | Déclencheur planifié + logique de lancement |
| `src/main/java/.../controller/PayrollController.java` | GET /api/v1/payroll/runs |
| `src/main/java/.../dto/csv/PayrollSummaryRow.java` | Record de ligne d'export |
