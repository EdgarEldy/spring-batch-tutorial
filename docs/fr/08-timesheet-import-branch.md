# Branche : feature/timesheet-import

Cette branche ajoute le premier step de `monthlyPayrollJob` : `importTimesheets`. Il lit
un fichier CSV de feuilles de temps, valide chaque ligne, écrit les lignes valides en base
de données, et enregistre les lignes rejetées dans une table dédiée - tout cela sans
arrêter le job quand des lignes individuelles sont invalides.

---

## Ce que vous allez apprendre

- Comment un step orienté chunk traite les données : reader, processor, writer, et ce
  qu'est un chunk
- Comment lire un fichier CSV avec `FlatFileItemReader` et le mapper sur un record Java
- Comment valider et transformer des éléments dans un `ItemProcessor`
- Comment fonctionne le mécanisme de skip de Spring Batch : `.faultTolerant().skip()` et
  `SkipListener`
- Comment `@StepScope` et la liaison tardive avec `@Value("#{jobParameters['key']}")` fonctionnent
- Comment lancer un job via l'API REST avec des `JobParameters` uniques

---

## Qu'est-ce qu'un step orienté chunk ?

Pensez à un chunk comme à une mini-transaction. Le reader lit les éléments un par un.
Quand il en a lu `chunkSize`, le processor les transforme tous, le writer les persiste
tous, et la transaction est commitée. Si quelque chose échoue à l'écriture, seul ce chunk
est annulé - les éléments des chunks précédemment committés ne sont pas affectés.

```
Lire élément 1 -> Lire élément 2 -> ... -> Lire élément N (taille du chunk)
  Traiter 1,  Traiter 2,  ...,  Traiter N
    Écrire [1..N] en une transaction
      Commit
Lire élément N+1 -> ...
```

Pour l'import CSV, cela signifie : si le fichier contient 1000 lignes avec une taille de
chunk de 100, le job effectue 10 écritures en base. Un échec sur la ligne 950 annule
uniquement les 100 dernières lignes, pas les 950 précédentes.

---

## TimesheetCsvItemReaderConfig - FlatFileItemReader

`FlatFileItemReader<TimesheetCsvRow>` lit une ligne à la fois depuis le fichier CSV. Il est
configuré comme bean `@StepScope` pour pouvoir recevoir le chemin du fichier depuis les
`JobParameters` via liaison tardive :

```java
@Bean
@StepScope
public FlatFileItemReader<TimesheetCsvRow> timesheetCsvItemReader(
        @Value("${payroll.import.csv-path}") Resource csvResource) {
    return new FlatFileItemReaderBuilder<TimesheetCsvRow>()
            .name("timesheetCsvItemReader")
            .resource(csvResource)
            .linesToSkip(1)   // ligne d'en-tête
            .delimited()
            .names("email", "workDate", "hoursWorked")
            .targetType(TimesheetCsvRow.class)
            .build();
}
```

`TimesheetCsvRow` est un record Java : `record TimesheetCsvRow(String email, String workDate,
String hoursWorked)`. Tous les champs arrivent comme des chaînes brutes - la validation a
lieu dans le processor.

---

## TimesheetItemProcessor - validation et transformation

Le processor transforme un `TimesheetCsvRow` brut en un `TimesheetEntry` persistable. Il
valide trois choses :

1. `hours_worked` doit être parseable comme un nombre, et doit être dans `(0, 24]`.
2. `work_date` doit être parseable comme une date ISO (`YYYY-MM-DD`).
3. L'`email` de la ligne doit correspondre à un `Employee` connu en base.

Tout échec lève `InvalidTimesheetRowException`. Le processor ne gère pas lui-même cette
exception - il la laisse se propager. La configuration `.skip(InvalidTimesheetRowException.class)`
du step la capture.

```java
Employee employee = employeeRepository.findByEmail(item.email())
    .orElseThrow(() -> new InvalidTimesheetRowException(
        "Unknown employee email: " + item.email()));
```

---

## Mécanisme de skip - tolérance aux erreurs

Sans configuration de skip, toute exception du processor ferait échouer l'intégralité du
step et du job. Avec elle :

```java
.faultTolerant()
.skipLimit(importSkipLimit)
.skip(InvalidTimesheetRowException.class)
.skipListener(timesheetSkipListener)
```

Quand `InvalidTimesheetRowException` est levée, Spring Batch incrémente le compteur de skip
et appelle `TimesheetSkipListener.onSkipInProcess(item, throwable)`. Le job continue avec
l'élément suivant. Si le compteur de skip dépasse `skipLimit`, le step échoue - cela
protège contre un fichier entièrement invalide traité silencieusement.

---

## TimesheetSkipListener - lignes rejetées

`TimesheetSkipListener` implémente `SkipListener<TimesheetCsvRow, TimesheetEntry>`. Sa
méthode `onSkipInProcess` persiste la ligne rejetée dans `rejected_timesheet_entries` :

```java
@Override
public void onSkipInProcess(TimesheetCsvRow item, Throwable t) {
    RejectedTimesheetEntry rejected = new RejectedTimesheetEntry();
    rejected.setRawLine(item.toString());
    rejected.setReason(t.getMessage());
    rejected.setPayrollRun(payrollRunRepository.getReferenceById(payrollRunId));
    rejectedTimesheetEntryRepository.save(rejected);
}
```

La ligne CSV brute est préservée verbatim, la raison est le message de l'exception, et la
ligne est liée au `PayrollRun` courant. Chaque rejet est ainsi traçable sans avoir à
fouiller les logs.

---

## ImportStepExecutionListener

`ImportStepExecutionListener` implémente `StepExecutionListener`. Sa méthode `afterStep`
lit `StepExecution.getReadCount()`, `getWriteCount()` et `getProcessSkipCount()` et
journalise un résumé : combien de lignes ont été lues, écrites et ignorées. Cela fournit
une piste d'audit rapide par exécution sans avoir à interroger directement
`rejected_timesheet_entries`.

---

## Lancement via l'API REST

`PayrollController.createAndLaunch` appelle `PayrollJobLauncherServiceImpl`, qui :

1. Crée une ligne `PayrollRun` avec `status = STARTED`.
2. Construit les `JobParameters` avec `payrollRunId` (l'id de la nouvelle ligne) et
   `period` (formaté `<année>-<mois>`).
3. Appelle `jobLauncher.run(monthlyPayrollJob, jobParameters)`.

Les deux paramètres rendent chaque exécution unique dans le `JobRepository`. Sans eux,
Spring Batch refuserait de lancer le même job deux fois, le considérant comme un doublon
de la première instance complétée.

---

## Fichiers clés

| Fichier | Rôle |
|---|---|
| `src/main/java/.../batch/importstep/TimesheetCsvItemReaderConfig.java` | Bean FlatFileItemReader |
| `src/main/java/.../batch/importstep/TimesheetItemProcessor.java` | Validation et transformation |
| `src/main/java/.../batch/importstep/TimesheetItemWriter.java` | Persistance JPA |
| `src/main/java/.../batch/importstep/TimesheetSkipListener.java` | Persistance des lignes rejetées |
| `src/main/java/.../batch/importstep/ImportStepExecutionListener.java` | Log résumé par step |
| `src/main/java/.../dto/csv/TimesheetCsvRow.java` | Record de ligne CSV brute |
| `src/main/resources/sample-data/timesheets-import-sample.csv` | Fichier d'import exemple |
