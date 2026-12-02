# Branche : feature/payroll-calculation

Cette branche ajoute deux steps supplémentaires à `monthlyPayrollJob`, enchaînés après
`importTimesheets` : `aggregateHoursPerEmployee` (un Tasklet) et `calculatePayslips` (un
step orienté chunk). Ensemble, ils lisent les données de feuilles de temps importées,
calculent le total des heures par employé, calculent le salaire brut et net, et persistent
un bulletin de paie pour chaque employé.

---

## Ce que vous allez apprendre

- Quand utiliser un Tasklet plutôt qu'un step orienté chunk, et pourquoi
- Comment transmettre de petites métadonnées entre steps via l'`ExecutionContext`
- Comment `JpaPagingItemReader` pagine une requête en base de données
- Comment implémenter le calcul brut/net avec un multiplicateur d'heures supplémentaires
- Pourquoi la requête d'agrégation s'exécute deux fois plutôt que d'être stockée dans
  l'`ExecutionContext`

---

## Step 2 - aggregateHoursPerEmployee (Tasklet)

Un Tasklet est le bon choix ici parce que l'opération complète est une seule requête SQL
`GROUP BY` - pas un flux d'éléments à traiter un par un. Utiliser un step orienté chunk
obligerait à inventer une abstraction d'élément artificielle là où il n'y en a aucune,
ajoutant de la complexité sans bénéfice.

```java
@Override
public RepeatStatus execute(StepContribution contribution, ChunkContext chunkContext) {
    List<EmployeeHoursAggregate> hoursPerEmployee =
        timesheetEntryRepository.aggregateHoursByEmployee(payrollRunId);

    long anomalyCount = hoursPerEmployee.stream()
        .filter(a -> a.totalHours().compareTo(anomalyThresholdHours) > 0)
        .count();

    ExecutionContext ctx = chunkContext.getStepContext()
        .getStepExecution().getExecutionContext();
    ctx.put("hasAnomalies", anomalyCount > 0);
    ctx.putInt("anomalyEmployeeCount", (int) anomalyCount);

    return RepeatStatus.FINISHED;
}
```

`RepeatStatus.FINISHED` signale que le Tasklet est terminé après un seul appel. Pour une
opération en une seule passe comme celle-ci, c'est toujours la valeur de retour.

---

## ExecutionContext : petites métadonnées uniquement

Après l'agrégation, `AggregateHoursTasklet` écrit deux valeurs dans l'`ExecutionContext`
du step : un booléen `hasAnomalies` et un entier `anomalyEmployeeCount`. Ce sont les seules
choses stockées là.

Les lignes agrégées elles-mêmes ne sont **pas** stockées dans l'`ExecutionContext`.
L'`ExecutionContext` est conçu pour les petites métadonnées (drapeaux, compteurs, offsets
de checkpoint), pas pour transmettre des collections d'objets entre steps. Y stocker une
liste de lignes agrégées gonflerait l'état sérialisé dans `BATCH_STEP_EXECUTION_CONTEXT`
et rendrait le step peu fiable pour de grands volumes.

La solution propre est de traiter l'agrégation comme une requête réutilisable, définie une
seule fois dans `TimesheetEntryRepository`, et appelée indépendamment par le Tasklet (pour
la détection d'anomalies) et par le reader (pour la pagination). Les deux appels produisent
les mêmes résultats pour le même `payrollRunId`.

---

## Step 3 - calculatePayslips (orienté chunk)

**EmployeeHoursItemReader** enveloppe un `JpaPagingItemReader` qui pagine sur
`TimesheetEntryRepository.aggregateHoursByEmployee(payrollRunId)`. Chaque page devient un
chunk. C'est le bon modèle pour le calcul : on ne connaît pas le nombre d'employés à
l'avance, et les données de chaque employé sont indépendantes, donc les traiter par chunks
est naturel.

**PayslipItemProcessor** calcule les chiffres du bulletin :

```java
// 160 premières heures au taux normal ; heures au-delà à 1,5x (heures supplémentaires)
BigDecimal normalHours = totalHours.min(OVERTIME_THRESHOLD);         // <= 160
BigDecimal overtimeHours = totalHours.subtract(normalHours).max(ZERO); // > 0 seulement si > 160
BigDecimal grossPay = normalHours.multiply(hourlyRate)
    .add(overtimeHours.multiply(hourlyRate.multiply(OVERTIME_MULTIPLIER)));
BigDecimal deductions = grossPay.multiply(deductionRate);
BigDecimal netPay = grossPay.subtract(deductions);
```

La méthode de calcul est intentionnellement pure (aucun appel en base, aucun contexte
Spring) : elle reçoit des entrées et retourne un résultat. Cela simplifie les tests en
isolation avec des cas limites exacts (exactement 160h, 160,01h).

**PayslipItemWriter** persiste chaque `Payslip` en base de données. Chaque chunk est
commité en une transaction.

---

## Pourquoi la même requête d'agrégation s'exécute deux fois

Le premier réflexe serait d'exécuter l'agrégation une seule fois dans le Tasklet et de
passer les résultats au reader via l'`ExecutionContext`. Cela fonctionnerait pour 5
employés mais échouerait pour 10 000 : l'`ExecutionContext` est sérialisé et stocké en
base à chaque commit, si bien que charger une grande collection dedans crée des problèmes
de performance et de stockage.

La solution propre est de traiter l'agrégation comme une requête réutilisable, définie une
fois dans `TimesheetEntryRepository`, et appelée indépendamment par les deux
consommateurs. La légère duplication d'exécution de requête est le bon compromis pour
garder l'`ExecutionContext` léger.

---

## Fichiers clés

| Fichier | Rôle |
|---|---|
| `src/main/java/.../batch/aggregationstep/AggregateHoursTasklet.java` | Agrégation des heures + détection d'anomalies |
| `src/main/java/.../batch/calculationstep/EmployeeHoursItemReader.java` | Lecture paginée des heures agrégées |
| `src/main/java/.../batch/calculationstep/PayslipItemProcessor.java` | Calcul brut/net |
| `src/main/java/.../batch/calculationstep/PayslipItemWriter.java` | Persistance des bulletins |
| `src/main/java/.../dto/csv/EmployeeHoursAggregate.java` | Record résultat d'agrégation par employé |
| `src/main/java/.../entity/Payslip.java` | Entité JPA Payslip |
