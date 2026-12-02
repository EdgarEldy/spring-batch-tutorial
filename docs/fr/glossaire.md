# Glossaire

Ce glossaire définit les termes Spring Batch utilisés dans ce projet. Chaque définition
inclut un exemple concret tiré de la base de code.

---

## Job

L'unité de travail de plus haut niveau. Un `Job` a un nom unique et contient un ou
plusieurs `Step`s exécutés dans un ordre défini ou un flux conditionnel. Spring Batch
enregistre chaque exécution de `Job` dans la table `BATCH_JOB_EXECUTION`.

**Dans ce projet :** `monthlyPayrollJob` est le job principal. Il enchaîne cinq steps :
import, agrégation, décision, calcul et export. `payrollFinalizeJob` est un second job
qui réutilise deux de ces steps pour le flux de reprise.

---

## Step

Une unité de travail discrète à l'intérieur d'un `Job`. Chaque step a un nom unique et
est soit orienté chunk, soit un Tasklet. Spring Batch enregistre chaque exécution de step
dans `BATCH_STEP_EXECUTION`.

**Dans ce projet :** `importTimesheets`, `aggregateHoursPerEmployee`, `calculatePayslips`,
`exportPayrollSummary`.

---

## Chunk

Un lot d'éléments traités ensemble dans une seule transaction. Le step lit `chunkSize`
éléments, les traite, les écrit, et commite. En cas d'échec à l'écriture, seul ce chunk
est annulé.

**Dans ce projet :** `importTimesheets` utilise une taille de chunk de 100 (configurable).
Toutes les 100 lignes de feuilles de temps valides sont écrites en base dans une
transaction.

---

## ItemReader

Une interface avec une seule méthode `read()` qui retourne un élément à la fois. Quand
tous les éléments ont été lus, elle retourne `null` pour signaler la fin de l'entrée.

**Dans ce projet :** `FlatFileItemReader<TimesheetCsvRow>` lit une ligne CSV par appel.
`EmployeeHoursItemReader` pagine sur les heures agrégées en base.

---

## ItemProcessor

Une interface avec une seule méthode `process(item)` qui transforme ou valide un élément.
Retourner `null` filtre l'élément (il n'est pas passé au writer).

**Dans ce projet :** `TimesheetItemProcessor` valide les heures et la date, résout
l'employé, et retourne un `TimesheetEntry`. `PayslipItemProcessor` calcule le brut, le net
et les déductions depuis un `EmployeeHoursAggregate`.

---

## ItemWriter

Une interface avec une seule méthode `write(chunk)` qui reçoit une liste d'éléments
traités et les persiste. Appelée une fois par chunk.

**Dans ce projet :** `TimesheetItemWriter` sauvegarde les lignes `TimesheetEntry`.
`PayslipItemWriter` sauvegarde les lignes `Payslip`.

---

## Tasklet

Une implémentation alternative de step pour un travail qui n'est pas naturellement
élément par élément. Implémente `Tasklet.execute(contribution, chunkContext)`, qui
s'exécute une fois et retourne `RepeatStatus.FINISHED`.

**Dans ce projet :** `AggregateHoursTasklet` exécute une seule requête SQL `GROUP BY`.
`ExportPayrollSummaryTasklet` exécute une requête et écrit un fichier.
`FlagForReviewTasklet` positionne `PayrollRun.status = AWAITING_REVIEW`.

---

## JobRepository

La couche de persistance de Spring Batch. Elle enregistre chaque `JobExecution` et
`StepExecution` en base. C'est ce qui rend les jobs redémarrables : au redémarrage,
Spring Batch interroge le `JobRepository` pour trouver quels steps se sont terminés et
reprend depuis le premier step incomplet.

**Dans ce projet :** `BatchConfig` fixe le `JobRepository` sur le même `DataSource`
PostgreSQL que le schéma métier. Les métadonnées vivent dans `BATCH_JOB_EXECUTION`,
`BATCH_STEP_EXECUTION` et les tables associées (créées par Flyway V2).

---

## JobParameters

Des paires clé/valeur passées au `Job` au moment du lancement. Spring Batch les utilise
pour identifier une instance de job unique : le même job avec des paramètres différents
est une instance différente.

**Dans ce projet :** chaque exécution reçoit `payrollRunId` (Long) et `period` (String,
formaté `<année>-<mois>`). Ces deux valeurs rendent chaque instance unique dans le
`JobRepository`.

---

## JobExecution

L'enregistrement d'une exécution spécifique d'un `Job` avec un jeu donné de
`JobParameters`. Stocké dans `BATCH_JOB_EXECUTION`. Porte le statut technique (`STARTED`,
`COMPLETED`, `FAILED`) et les dates de début/fin.

**Dans ce projet :** `JobExecution.status` est un statut technique géré par Spring Batch.
Il est toujours maintenu strictement distinct de `PayrollRun.status`, qui est le statut
métier géré par le code applicatif.

---

## StepExecution

L'enregistrement d'une exécution d'un `Step` au sein d'un `JobExecution`. Stocké dans
`BATCH_STEP_EXECUTION`. Porte le nombre de lectures, d'écritures, d'ignores, et
l'`ExecutionContext` du step.

**Dans ce projet :** `ImportStepExecutionListener` lit `StepExecution.getReadCount()` et
`getWriteCount()` dans son callback `afterStep` pour journaliser un résumé.

---

## ExecutionContext

Une map clé/valeur attachée à un `JobExecution` ou à un `StepExecution`. Utilisée pour
transmettre de petites métadonnées entre steps (drapeaux, compteurs, offsets de checkpoint).
Sérialisée et stockée en base à chaque commit.

**Dans ce projet :** `AggregateHoursTasklet` écrit `hasAnomalies` (booléen) et
`anomalyEmployeeCount` (entier) dans l'`ExecutionContext` du step. `AnomalyReviewDecider`
lit `hasAnomalies` depuis ce même contexte via le paramètre `StepExecution` qu'il reçoit.

---

## JobExecutionDecider

Une interface qui retourne un `FlowExecutionStatus` pour router le flux du job vers un
step différent en fonction de conditions à l'exécution. L'alternative au fait d'échouer
le job sur une exception métier.

**Dans ce projet :** `AnomalyReviewDecider` lit `hasAnomalies` depuis l'`ExecutionContext`
du step précédent et retourne soit `REVIEW_REQUIRED` soit `PROCEED`. Le flux du job
utilise ces chaînes dans `.on("REVIEW_REQUIRED").to(flagForReview)` et
`.on("PROCEED").to(calculatePayslips)`.

---

## @StepScope

Un scope Spring Batch qui crée une nouvelle instance du bean pour chaque exécution de
step. Obligatoire pour les beans qui ont besoin de lire les `JobParameters` à l'exécution
(et non au démarrage) via `@Value("#{jobParameters['key']}")`.

**Dans ce projet :** `AggregateHoursTasklet`, `TimesheetSkipListener` et
`ExportPayrollSummaryTasklet` sont tous des beans `@StepScope` qui lisent `payrollRunId`
depuis les `JobParameters` via liaison tardive.

---

## Partitioner

Une interface qui divise un jeu de données en N maps `ExecutionContext` indépendantes, une
par partition. Chaque partition est traitée par un step worker, potentiellement en
parallèle.

**Dans ce projet :** `EmployeePartitioner` divise l'espace des ids d'employés en N tranches
contiguës et non chevauchantes. L'`ExecutionContext` de chaque partition porte `minId` et
`maxId`. `EmployeeHoursItemReader` relit ces valeurs pour filtrer sa requête sur la plage
de la partition.

---

## PartitionStep

Un step master qui utilise un `Partitioner` pour créer N maps `ExecutionContext`, puis
exécute un step worker pour chaque map, potentiellement en parallèle via un `TaskExecutor`.

**Dans ce projet :** `calculatePayslips` dans `feature/parallel-processing` est un
`PartitionStep` qui distribue le travail à `calculatePayslipsWorker` via un
`ThreadPoolTaskExecutor`.

---

## SkipListener

Un listener appelé quand un élément est ignoré suite à un `.skip(ExceptionClass.class)`
configuré. Méthodes : `onSkipInRead`, `onSkipInProcess`, `onSkipInWrite`.

**Dans ce projet :** `TimesheetSkipListener.onSkipInProcess` persiste la ligne CSV ignorée
dans `rejected_timesheet_entries` avec la ligne brute et la raison.

---

## StaxEventItemReader

Un reader Spring Batch qui utilise l'API Java StAX (Streaming API for XML) pour parcourir
un document XML en avant, émettant un fragment par appel à `read()`. L'élément racine du
fragment est déclaré via `addFragmentRootElements(...)`. Chaque fragment correspondant est
passé à un `Unmarshaller` (en général `Jaxb2Marshaller`) pour produire un objet Java.

**Dans ce projet :** `timesheetXmlItemReader` lit les fragments `<timesheet>` depuis
`timesheets-import-sample.xml`, chacun désérialisé en un `TimesheetXmlRow`.

---

## StaxEventItemWriter

Un writer Spring Batch qui sérialise une liste d'objets Java en éléments XML et les écrit
sous une balise racine configurable, produisant un document XML valide. Les objets sont
sérialisés via un `Marshaller` configuré (en général `Jaxb2Marshaller`).

**Dans ce projet :** `ExportPayrollSummaryXmlTasklet` pilote un `StaxEventItemWriter` pour
écrire des items `PayrollSummaryXmlRow` sous une balise racine `<payrollSummary>`.

---

## Jaxb2Marshaller

L'adaptateur Spring sur l'API JAXB. Implémente à la fois `Marshaller` (écriture Java vers
XML) et `Unmarshaller` (lecture XML vers Java), ce qui permet à une seule instance de
servir à la fois `StaxEventItemReader` et `StaxEventItemWriter`. Quand il est instancié
par programmation (pas en tant que `@Bean`), `afterPropertiesSet()` doit être appelé
explicitement pour construire le `JAXBContext`.

**Dans ce projet :** utilisé dans `TimesheetXmlItemReaderConfig` pour désérialiser les
fragments `<timesheet>` et dans `ExportPayrollSummaryXmlTasklet` pour sérialiser les objets
`PayrollSummaryXmlRow`.

---

## @XmlRootElement

Une annotation JAXB qui fait correspondre une classe Java à un nom d'élément XML. Appliquée
à la déclaration de classe, elle indique à JAXB le nom d'élément à utiliser lors de la
sérialisation et l'élément à faire correspondre lors de la désérialisation.

**Dans ce projet :** `@XmlRootElement(name = "timesheet")` sur `TimesheetXmlRow` et
`@XmlRootElement(name = "payrollEntry")` sur `PayrollSummaryXmlRow`.

---

## @XmlAccessorType

Une annotation JAXB qui contrôle comment les champs et propriétés sont liés aux éléments
XML. `XmlAccessType.FIELD` signifie que tous les champs non-statiques et non-transients
sont liés automatiquement, sans avoir besoin de `@XmlElement` sur chacun (bien que
`@XmlElement` puisse toujours être ajouté pour nommer explicitement un élément).

**Dans ce projet :** les deux DTOs JAXB utilisent `@XmlAccessorType(XmlAccessType.FIELD)`
pour que tous les champs soient liés sans annotations par champ.
