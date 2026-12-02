# Gestion des erreurs

Ce projet distingue trois types d'erreurs : les erreurs HTTP gérées par
`GlobalExceptionHandler`, les erreurs au niveau des éléments gérées par le mécanisme de
skip de Spring Batch, et les erreurs d'état métier signalées par `PayrollRun.status`.

---

## Erreurs HTTP - GlobalExceptionHandler

`@RestControllerAdvice` avec une méthode `@ExceptionHandler` par type d'exception. Chaque
gestionnaire retourne `ResponseEntity<ApiResponse<ErrorResponse>>` avec `success = false`.

```java
@ExceptionHandler(ResourceNotFoundException.class)
ResponseEntity<ApiResponse<ErrorResponse>> handleNotFound(...) { ... }   // 404

@ExceptionHandler(MethodArgumentNotValidException.class)
ResponseEntity<ApiResponse<ErrorResponse>> handleValidation(...) { ... } // 400

@ExceptionHandler(BusinessRuleException.class)
ResponseEntity<ApiResponse<ErrorResponse>> handleBusinessRule(...) { ... } // 422

@ExceptionHandler(Exception.class)
ResponseEntity<ApiResponse<ErrorResponse>> handleGeneric(...) { ... }    // 500
```

`ErrorResponse` porte `timestamp`, `status`, `error`, `message`, `path` et une liste
optionnelle `fieldErrors` (remplie uniquement pour les erreurs de validation 400).

Un exemple concret de `BusinessRuleException` : appeler
`POST /api/v1/payroll/runs/{id}/resume` sur un cycle qui n'est pas actuellement en
`AWAITING_REVIEW` retourne 422 avec un message descriptif, plutôt que de lancer
silencieusement le mauvais job.

---

## Erreurs au niveau élément - mécanisme de skip

Le step `importTimesheets` est configuré comme tolérant aux erreurs :

```java
.faultTolerant()
.skipLimit(importSkipLimit)
.skip(InvalidTimesheetRowException.class)
.skipListener(timesheetSkipListener)
```

Quand `TimesheetItemProcessor` lève `InvalidTimesheetRowException` (employé inconnu, heures
invalides, date invalide), le step ne se termine pas en erreur. Il incrémente le compteur
de skip et appelle `TimesheetSkipListener.onSkipInProcess(item, throwable)`.

`TimesheetSkipListener` persiste la ligne rejetée dans `rejected_timesheet_entries` :

```java
RejectedTimesheetEntry rejected = new RejectedTimesheetEntry();
rejected.setRawLine(item.toString());
rejected.setReason(throwable.getMessage());
rejected.setPayrollRun(payrollRunRepository.getReferenceById(payrollRunId));
rejectedTimesheetEntryRepository.save(rejected);
```

Aucun rejet n'est jamais abandonné silencieusement. Chaque ligne ignorée est traçable : la
ligne CSV brute est préservée, la raison est enregistrée, et la ligne est liée au
`PayrollRun` qui l'a produite. `ImportStepExecutionListener` journalise un résumé
lu/écrit/ignoré à la fin du step.

Si le compteur de skip dépasse `skipLimit`, le step échoue. Cela évite qu'un fichier
entièrement invalide soit traité silencieusement avec zéro ligne valide écrite.

---

## Erreurs d'état métier - PayrollRun.status

`PayrollRun.status` est l'état métier d'un cycle de paie. Ce n'est jamais la même chose
que `JobExecution.status`, qui est l'état d'exécution technique de Spring Batch.

| `PayrollRun.status` | Quand il est positionné |
|---|---|
| `STARTED` | Au `POST /api/v1/payroll/runs`, avant le lancement du job |
| `AWAITING_REVIEW` | Par `FlagForReviewTasklet` quand des anomalies sont détectées |
| `COMPLETED` | Par `ExportPayrollSummaryTasklet` après un export réussi |
| `FAILED` | Dans le gestionnaire d'exception quand le `JobExecution` échoue techniquement |

Quand le job détecte des heures anomaliques, il route vers `FlagForReviewTasklet` et le
`JobExecution` se termine normalement (`BatchStatus.COMPLETED`). Du point de vue de Spring
Batch, le job a fait exactement ce pour quoi il était conçu (signaler le cycle pour revue),
même si le résultat métier n'est pas encore `COMPLETED`. Confondre les deux statuts
briserait la sémantique de redémarrage : un `JobExecution` en état `COMPLETED` ne peut pas
être redémarré, mais un `PayrollRun` en `AWAITING_REVIEW` doit pouvoir être repris.

---

## Anomalie vs. échec technique

Un employé avec 350 heures dans un mois est une anomalie métier, pas une erreur technique.
Le job ne doit pas échouer : il doit router vers la branche de revue, préserver toutes les
données déjà écrites, et attendre une décision humaine. L'utilisation d'un
`JobExecutionDecider` pour ce routage est le pattern idiomatique de Spring Batch. Faire
échouer le step ou lever une exception confondrait une exception métier avec une erreur
technique et forcerait une ré-exécution complète plutôt qu'une reprise ciblée.
