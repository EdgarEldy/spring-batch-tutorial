# Branche : feature/conditional-flow

Cette branche insère un point de décision entre `aggregateHoursPerEmployee` et
`calculatePayslips`. Quand l'agrégation détecte des employés avec des heures anomaliques,
le job est routé vers un step de revue au lieu de procéder directement au calcul des
bulletins. Cela modélise un vrai workflow de paie : les données anomaliques doivent être
vérifiées par un humain avant la finalisation.

---

## Ce que vous allez apprendre

- Ce qu'est un `JobExecutionDecider` et quand l'utiliser plutôt que de faire échouer le job
- Comment router un job conditionnellement avec `.on("STATUT").to(step)`
- Pourquoi `PayrollRun.status = AWAITING_REVIEW` et `JobExecution.status = COMPLETED`
  peuvent coexister sans contradiction
- Comment un second bean `Job` (`payrollFinalizeJob`) permet de reprendre un cycle en pause
- Comment appliquer une règle métier (422 sur une reprise invalide) dans la couche service

---

## Le modèle à deux statuts en pratique

Avant cette branche, il n'existait qu'un seul modèle mental : le job se termine ou
échoue. Cette branche introduit un état métier qui se situe entre les deux :
`AWAITING_REVIEW`.

`PayrollRun.status` est la réponse métier à "que fait ce cycle de paie ?" : `STARTED`,
`AWAITING_REVIEW`, `COMPLETED` ou `FAILED`. Il est positionné par le code applicatif
(Tasklets, méthodes de service).

`JobExecution.status` est la réponse de Spring Batch à "qu'a fait le framework de job ?" :
`COMPLETED`, `FAILED`, `STARTED`, etc. Il reflète si le job a exécuté ses steps sans
erreur technique.

Quand des anomalies sont détectées, `FlagForReviewTasklet` positionne
`PayrollRun.status = AWAITING_REVIEW` et retourne `RepeatStatus.FINISHED`. Le step
`flagForReview` se termine normalement, et le `JobExecution` aussi. Du point de vue de
Spring Batch, le job a fait exactement ce pour quoi il était configuré : exécuter la
branche anomalie jusqu'à la fin. `JobExecution.status = COMPLETED` est correct. Le cycle
de paie n'est pas terminé du point de vue métier (`PayrollRun.status = AWAITING_REVIEW`),
mais c'est une préoccupation différente, suivie par un champ de statut différent.

Si le job avait échoué sur la détection d'anomalies, la sémantique de redémarrage serait
cassée : Spring Batch ne permet pas de redémarrer une exécution `COMPLETED`, mais le métier
exige de reprendre un cycle qui a complété l'étape de détection d'anomalies. La séparation
des deux statuts résout cela.

---

## AnomalyReviewDecider

`AnomalyReviewDecider` implémente `JobExecutionDecider` :

```java
@Override
public FlowExecutionStatus decide(JobExecution jobExecution, StepExecution stepExecution) {
    boolean hasAnomalies = stepExecution.getExecutionContext()
        .get(AggregateHoursTasklet.HAS_ANOMALIES_KEY, Boolean.class, false);

    return hasAnomalies ? REVIEW_REQUIRED : PROCEED;
}
```

Le paramètre `stepExecution` est le `StepExecution` du step le plus récemment exécuté dans
le flux, soit `aggregateHoursPerEmployee`. Le decider lit le drapeau `hasAnomalies`
directement depuis l'`ExecutionContext` de ce step, sans aucune promotion au niveau du job.

Les deux valeurs de retour possibles sont des constantes `FlowExecutionStatus` distinctes :
`REVIEW_REQUIRED` et `PROCEED`. Ces chaînes sont celles que le flux du job utilise dans
ses clauses `.on(...)`.

---

## Câblage du flux du job

Le flux du job dans `PayrollJobConfig` se lit ainsi :

```java
.start(importTimesheets)
.next(aggregateHoursPerEmployee)
.next(anomalyReviewDecider)
    .on("REVIEW_REQUIRED").to(flagForReview)
.from(anomalyReviewDecider)
    .on("PROCEED").to(calculatePayslips)
.next(exportPayrollSummary)
.end()
```

Après `anomalyReviewDecider`, deux chemins divergent :
- `REVIEW_REQUIRED` : exécute `flagForReview`, puis le job se termine (avec statut `COMPLETED`).
- `PROCEED` : exécute `calculatePayslips`, puis `exportPayrollSummary`, puis se termine.

Le `.next(exportPayrollSummary)` après `.on("PROCEED").to(calculatePayslips)` attache
l'export uniquement au chemin PROCEED - le chemin REVIEW_REQUIRED se termine à
`flagForReview`.

---

## FlagForReviewTasklet

Un Tasklet simple qui positionne `PayrollRun.status = AWAITING_REVIEW` et retourne
`RepeatStatus.FINISHED` :

```java
PayrollRun payrollRun = payrollRunRepository.getReferenceById(payrollRunId);
payrollRun.setStatus(PayrollRunStatus.AWAITING_REVIEW);
payrollRunRepository.save(payrollRun);
return RepeatStatus.FINISHED;
```

C'est le seul endroit qui positionne `AWAITING_REVIEW`. Il possède cette transition,
exactement comme `ExportPayrollSummaryTasklet` possède la transition vers `COMPLETED`.

---

## payrollFinalizeJob et l'endpoint de reprise

`payrollFinalizeJob` est un second bean `Job` qui réutilise exactement les mêmes beans de
steps `calculatePayslips` et `exportPayrollSummary` :

```java
@Bean
public Job payrollFinalizeJob(JobRepository jobRepository,
        Step calculatePayslips, Step exportPayrollSummary) {
    return new JobBuilder("payrollFinalizeJob", jobRepository)
        .start(calculatePayslips)
        .next(exportPayrollSummary)
        .build();
}
```

Son nom est différent de `monthlyPayrollJob`, ce qui a de l'importance : Spring Batch
identifie une instance de job par la combinaison du nom du job et des `JobParameters`. Deux
jobs avec des noms différents mais les mêmes paramètres sont des instances différentes et
ne se collisionnent jamais dans le `JobRepository`.

`POST /api/v1/payroll/runs/{id}/resume` appelle `PayrollJobLauncherServiceImpl.resume`,
qui vérifie que le `PayrollRun` est actuellement `AWAITING_REVIEW` (en levant une
`BusinessRuleException` sinon), remet son statut à `STARTED`, et lance `payrollFinalizeJob`
avec les mêmes paramètres `payrollRunId` et `period` que le cycle original.

---

## Fichiers clés

| Fichier | Rôle |
|---|---|
| `src/main/java/.../batch/decision/AnomalyReviewDecider.java` | Decider de routage |
| `src/main/java/.../batch/reviewstep/FlagForReviewTasklet.java` | Transition AWAITING_REVIEW |
| `src/main/java/.../batch/PayrollJobConfig.java` | Câblage du flux conditionnel + payrollFinalizeJob |
| `src/main/java/.../controller/PayrollController.java` | POST /api/v1/payroll/runs/{id}/resume |
