# Traitement par lots

Ce document retrace `monthlyPayrollJob` du déclenchement jusqu'à la complétion, en
couvrant les cinq steps dans l'ordre, le routage conditionnel, et le partitionnement ajouté
dans `feature/parallel-processing`.

---

## monthlyPayrollJob en un coup d'oeil

```
importTimesheets (orienté chunk)
       |
       v
aggregateHoursPerEmployee (Tasklet)
       |
       v
anomalyReviewDecider (JobExecutionDecider)
       |
 REVIEW_REQUIRED         PROCEED
       |                    |
       v                    v
flagForReview          calculatePayslips (partitionné)
  (Tasklet)                 |
                            v
                   exportPayrollSummary (Tasklet)
                            |
                   PayrollRun.status = COMPLETED
```

Le job est lancé par `POST /api/v1/payroll/runs`, qui crée une ligne `PayrollRun`
(`status = STARTED`) et appelle `JobLauncher.run(monthlyPayrollJob, jobParameters)`. Chaque
exécution reçoit deux `JobParameters` qui l'identifient de façon unique :

- `payrollRunId` (Long) : l'id en base de données de la ligne `PayrollRun`
- `period` (String) : formaté `<année>-<mois>`, utilisé pour nommer le fichier d'export

---

## Step 1 - importTimesheets

**Type :** orienté chunk (`FlatFileItemReader` -> `TimesheetItemProcessor` -> `TimesheetItemWriter`)

`FlatFileItemReader<TimesheetCsvRow>` lit une ligne CSV à la fois depuis le fichier
d'import. `TimesheetItemProcessor` valide chaque ligne : `hours_worked` doit être un
nombre dans `(0, 24]`, `work_date` doit être une date ISO valide, et l'email de la ligne
doit correspondre à un employé connu. Tout échec lève `InvalidTimesheetRowException`, que
le step est configuré pour ignorer :

```java
.faultTolerant()
.skipLimit(importSkipLimit)
.skip(InvalidTimesheetRowException.class)
.skipListener(timesheetSkipListener)
```

`TimesheetSkipListener` persiste chaque ligne rejetée dans `rejected_timesheet_entries`
avec la ligne CSV brute originale et la raison du rejet, liée au `PayrollRun` courant.
`ImportStepExecutionListener` journalise un résumé lu/écrit/ignoré à la fin du step.

---

## Step 2 - aggregateHoursPerEmployee

**Type :** Tasklet

Une seule requête SQL groupée (`SUM(hours_worked) GROUP BY employee_id`) sur les feuilles
de temps du cycle courant. C'est un Tasklet parce que le travail se résume à un appel SQL,
et non à une transformation élément par élément.

Après l'agrégation, le tasklet vérifie si un employé a dépassé le seuil d'anomalie (par
défaut 300 h/mois) et écrit deux valeurs dans l'`ExecutionContext` du step :

```java
executionContext.put("hasAnomalies", hasAnomalies);
executionContext.putInt("anomalyEmployeeCount", (int) anomalyCount);
```

Seules ces deux métadonnées vont dans l'`ExecutionContext`. Les lignes agrégées elles-mêmes
n'y sont jamais stockées : l'`ExecutionContext` est prévu pour les petites métadonnées, pas
pour les données volumineuses. `EmployeeHoursItemReader` recalcule la même agrégation de
façon indépendante via la même méthode de repository au step 4.

---

## Step 3 (branchement) - anomalyReviewDecider

**Type :** `JobExecutionDecider`

`AnomalyReviewDecider.decide(jobExecution, stepExecution)` lit le drapeau `hasAnomalies`
depuis le `StepExecution` passé en second argument (le `StepExecution` du dernier step
exécuté, soit `aggregateHoursPerEmployee`).

- Retourne `REVIEW_REQUIRED` si `hasAnomalies == true`. Le flux route vers `flagForReview`.
- Retourne `PROCEED` si `hasAnomalies == false`. Le flux continue vers `calculatePayslips`.

> Aucun `ExecutionContextPromotionListener` n'est nécessaire pour promouvoir le drapeau
> au niveau du job. Le decider reçoit directement le `StepExecution` du step précédent en
> paramètre et lit le drapeau depuis son `ExecutionContext`.

Sur le chemin `REVIEW_REQUIRED`, `FlagForReviewTasklet` positionne
`PayrollRun.status = AWAITING_REVIEW` et retourne `RepeatStatus.FINISHED`. Le `JobExecution`
lui-même se termine avec `BatchStatus.COMPLETED` - un cycle de paie anomaleux est une
exception métier, pas un échec technique.

---

## Step 4 - calculatePayslips

**Type :** orienté chunk (master/worker partitionné)

`EmployeeHoursItemReader` relance la requête d'agrégation en lecture paginée, une page par
chunk. `PayslipItemProcessor` calcule :

- `gross_pay = total_hours * hourly_rate`, avec un multiplicateur 1,5x sur les heures
  au-delà de 160/mois
- `deductions` comme pourcentage fixe du `gross_pay`
- `net_pay = gross_pay - deductions`

`PayslipItemWriter` persiste chaque `Payslip` en base de données.

Dans `feature/parallel-processing`, ce step devient un step master/worker partitionné.
`EmployeePartitioner` divise l'espace des ids d'employés en N tranches contiguës et non
chevauchantes. Chaque tranche s'exécute comme un step worker indépendant
(`calculatePayslipsWorker`) sur un `ThreadPoolTaskExecutor` dédié. Le step master est
publié sous le même nom de bean `calculatePayslips`, si bien que ni `monthlyPayrollJob`
ni `payrollFinalizeJob` ne changent.

---

## Step 5 - exportPayrollSummary

**Type :** Tasklet

Une requête joignant `Payslip` et `Employee` pour le cycle courant, l'écriture CSV de
l'intégralité du résultat via `FlatFileItemWriter`, et la transition
`PayrollRun.status = COMPLETED`.

Le fichier de sortie est nommé `payroll-summary-<period>.csv` où `period` est injecté via
`@Value("#{jobParameters['period']}")` (liaison tardive, `@StepScope`). L'utilisation de
`@StepScope` est obligatoire ici : `period` n'est connu qu'au moment de l'exécution, pas
au démarrage du contexte Spring.

---

## payrollFinalizeJob

Un second bean `Job` qui réutilise exactement les mêmes beans de steps `calculatePayslips`
et `exportPayrollSummary`. Il est lancé par `POST /api/v1/payroll/runs/{id}/resume` quand
un `PayrollRun` est en `AWAITING_REVIEW`. Son nom distinct (`payrollFinalizeJob` vs.
`monthlyPayrollJob`) garantit qu'un lancement de reprise ne collisionne jamais avec
l'instance originale dans le `JobRepository`, même si les deux partagent les mêmes valeurs
de paramètres `payrollRunId`/`period`.
