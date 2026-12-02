# Vue d'ensemble de Spring Batch

Spring Batch est un framework pour construire des jobs de traitement par lots fiables et
redémarrables en Java. Il fournit l'infrastructure nécessaire pour lire des données depuis
une source, les transformer, et écrire les résultats vers une destination, avec un support
natif du traitement orienté chunk, de la tolérance aux erreurs, du redémarrage de job, et
de l'historique d'exécution stocké dans une base de données relationnelle.

---

## Concepts clés

### Job

Un `Job` est l'unité de travail de plus haut niveau. Il possède un nom unique et est
composé d'un ou plusieurs `Step`s exécutés dans un ordre défini (ou un flux conditionnel).
`monthlyPayrollJob` est le job principal de ce projet : il importe les feuilles de temps,
agrège les heures, calcule les bulletins de paie, et exporte un fichier récapitulatif.

### Step

Un `Step` est une partie discrète du travail au sein d'un `Job`. Chaque step a un nom
unique (`importTimesheets`, `aggregateHoursPerEmployee`, `calculatePayslips`, ...). Spring
Batch supporte deux implémentations équivalentes :

- **Step orienté chunk** : `ItemReader` lit les éléments un par un, `ItemProcessor` les
  transforme, et `ItemWriter` les écrit par lot (chunks). Utilisé quand le traitement est
  naturellement élément par élément : import CSV, calcul des bulletins.
- **Step Tasklet** : `Tasklet.execute(...)` est appelé une fois et effectue une seule
  unité de travail atomique. Utilisé quand le travail n'est pas naturellement élément par
  élément : une agrégation SQL groupée, l'écriture d'un fichier.

### JobRepository

Le `JobRepository` est la couche de persistance de Spring Batch. Il enregistre chaque
`JobExecution` et `StepExecution` dans les tables `BATCH_JOB_EXECUTION`,
`BATCH_STEP_EXECUTION`, et les tables associées. C'est ce qui rend les jobs redémarrables :
Spring Batch sait exactement quels steps se sont terminés et lesquels ont échoué, si bien
qu'un job redémarré reprend là où il s'était arrêté.

### JobParameters

Les `JobParameters` sont des paires clé/valeur passées au job au moment du lancement.
Spring Batch les utilise pour identifier une instance de job unique : lancer
`monthlyPayrollJob` avec `payrollRunId=1, period=2026-01` crée une instance différente de
`payrollRunId=2, period=2026-02`. Chaque exécution dans ce projet reçoit les deux
paramètres pour éviter les collisions d'instance dans le `JobRepository`.

### ExecutionContext

L'`ExecutionContext` est un dictionnaire clé/valeur attaché à un `JobExecution` ou à un
`StepExecution`. Les steps l'utilisent pour transmettre de petites métadonnées entre eux
(un drapeau booléen, un compteur) sans charger de données volumineuses en mémoire.
`AggregateHoursTasklet` écrit un drapeau `hasAnomalies` et un compteur d'anomalies dans
l'`ExecutionContext` du step, que `AnomalyReviewDecider` lit ensuite.

### ItemReader / ItemProcessor / ItemWriter

Les trois interfaces qui composent un step orienté chunk :

- `ItemReader<T>` retourne un élément à la fois (`null` signale la fin de l'entrée). Spring
  Batch fournit `FlatFileItemReader` pour les fichiers CSV et `JpaPagingItemReader` pour les
  lectures paginées en base.
- `ItemProcessor<I, O>` transforme ou valide un élément. Retourner `null` signale que
  l'élément doit être filtré (non écrit).
- `ItemWriter<T>` reçoit un chunk (une liste d'éléments traités) et les écrit tous en une
  seule opération.

### Tasklet

`Tasklet.execute(StepContribution, ChunkContext)` est appelé de façon répétée jusqu'à ce
qu'il retourne `RepeatStatus.FINISHED`. Pour une opération en une seule passe (une requête
SQL, l'écriture d'un fichier), le retour est toujours `FINISHED` au premier appel.

### JobExecutionDecider

`JobExecutionDecider.decide(JobExecution, StepExecution)` retourne une `FlowExecutionStatus`
que le flux du job utilise pour choisir quel step exécuter ensuite. C'est la façon
idiomatique d'introduire un routage conditionnel entre les steps sans échouer le job sur
une exception métier.

---

## Historique des versions de Spring Batch

Spring Batch a été développé à l'origine par Accenture et SpringSource (désormais
VMware/Broadcom) et rendu open-source en 2007. Il a évolué significativement au cours de
cinq versions majeures.

**Spring Batch 1.x (2007-2008)** - première version open-source. Introduit les abstractions
centrales : `Job`, `Step`, `ItemReader`, `ItemProcessor`, `ItemWriter`, `JobRepository`, et
le modèle de traitement orienté chunk. La configuration était entièrement XML.

**Spring Batch 2.x (2009-2012)** - introduction de la configuration Java en alternative au
XML, meilleure intégration avec Spring 3.x, `@StepScope` et `@JobScope`, l'interface
`JobExecutionDecider` pour les flux conditionnels, et les steps partitionnés pour le
traitement parallèle.

**Spring Batch 3.x (2014-2016)** - alignement sur Spring Framework 4. Amélioration de la
configuration par annotations (`@EnableBatchProcessing`), meilleure intégration Hibernate
et JPA, APIs builder plus claires pour la définition des steps et jobs.

**Spring Batch 4.x (2017-2022)** - abandon de la configuration XML au profit du DSL Java.
Introduction de `JobBuilderFactory` et `StepBuilderFactory`, steps multi-threadés, builders
améliorés pour `FlatFileItemReader` et `FlatFileItemWriter`, auto-configuration Spring Boot
via `spring-boot-starter-batch`. C'est la version la plus documentée et celle sur laquelle
la majorité des tutoriels sont écrits.

**Spring Batch 5.x (2023)** - publié avec Spring Boot 3 et Spring Framework 6 (migration
vers l'espace de noms Jakarta EE : `javax.*` -> `jakarta.*`). Suppression des classes
`JobBuilderFactory` et `StepBuilderFactory` dépréciées au profit de `JobBuilder` et
`StepBuilder` recevant un `JobRepository` injecté directement. `@EnableBatchProcessing`
est devenu optionnel avec l'auto-configuration qui prend le relais.

**Spring Batch 6.x (2025) - ce projet** - publié avec Spring Boot 4.1.x et Spring
Framework 7. Continue sur l'espace de noms Jakarta EE. Le package de certaines classes
d'infrastructure a changé (ex. `FlatFileItemWriter` est maintenant sous
`batch.infrastructure.item.file`). `JdbcDefaultBatchConfiguration` remplace
`@EnableBatchProcessing` comme façon recommandée de personnaliser le `JobRepository` et
le `PlatformTransactionManager`. La signature moderne de `decide` sur `JobExecutionDecider`
reçoit directement le `StepExecution` du dernier step exécuté en second argument, sans
nécessiter de listener de promotion.

---

## Pourquoi Spring Batch pour la paie ?

Un cycle de paie est un cas d'usage paradigmatique pour le traitement par lots :

- **Volume important** : des milliers de lignes de feuilles de temps importées en une
  seule opération.
- **Tolérance aux erreurs** : une ligne CSV invalide ne doit pas interrompre l'intégralité
  de l'import ; elle doit être ignorée et enregistrée dans `rejected_timesheet_entries`.
- **Redémarrage** : si un cycle échoue en cours de route, il doit pouvoir reprendre depuis
  le step en échec, et non recommencer depuis le début.
- **Auditabilité** : chaque exécution, chaque step, chaque ligne rejetée doit être
  traçable. Les tables `BATCH_JOB_EXECUTION` et `BATCH_STEP_EXECUTION` fournissent cela
  nativement.
- **Séparation des préoccupations** : la logique d'import, d'agrégation, de calcul et
  d'export vit chacune dans son propre step et peut être testée de façon isolée.

Une boucle ad hoc ou un service `@Transactional` planifié gèrerait le chemin nominal, mais
n'offrirait pas le redémarrage, la gestion des rejets, l'historique d'exécution, ni aucun
des outils de supervision que Spring Batch fournit nativement.
