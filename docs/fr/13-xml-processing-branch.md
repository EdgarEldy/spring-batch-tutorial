# Branche : feature/xml-processing

Cette branche ajoute un second pipeline batch qui lit les données de feuilles de temps
depuis un fichier XML plutôt qu'un CSV. Chaque step qui n'est pas spécifique au format
(agrégation, calcul des bulletins, détection d'anomalies) est réutilisé à l'identique,
démontrant que le changement de format d'entrée est entièrement contenu dans les couches
reader, processor et writer.

---

## Ce que vous allez apprendre

- Comment `StaxEventItemReader` parcourt les fragments XML item par item
- Comment `StaxEventItemWriter` écrit une liste d'objets dans un document XML valide
- Pourquoi les DTOs JAXB doivent être des classes ordinaires et non des records Java
- Comment `Jaxb2Marshaller` fait le pont entre JAXB et Spring Batch
- Comment déclarer `addFragmentRootElements` pour indiquer au reader quel élément est un item
- Pourquoi `StaxEventItemReader` requiert `@StepScope`
- Comment réutiliser un bean `Step` dans plusieurs beans `Job`
- Comment éviter une injection silencieuse via `@Primary` avec `@Qualifier`
- Pourquoi les valeurs des champs XML doivent être échappées avant d'être stockées comme trace de rejet

---

## Pourquoi XML en parallèle du CSV ?

Le pipeline CSV fonctionne déjà. Cette branche ne le remplace pas ; elle coexiste avec
lui. L'objectif est de montrer que le contrat reader/processor/writer de Spring Batch
découple la logique métier du format d'entrée : `aggregateHoursPerEmployee`,
`flagForReview`, `anomalyReviewDecider` et `calculatePayslips` sont identiques entre les
deux pipelines. Seuls `importTimesheets` et `exportPayrollSummary` ont des implémentations
spécifiques XML.

C'est le même principe que le pattern contrat/implémentation de la couche service : le
contrat du step (ce qu'il lit, ce qu'il écrit) est stable ; l'implémentation (CSV ou XML)
est interchangeable.

---

## StaxEventItemReader

`StaxEventItemReader<T>` est le reader XML standard de Spring Batch. Il utilise l'API
Java StAX (Streaming API for XML) pour parcourir le document en avant, émettant un
fragment par appel à `read()` plutôt que de charger le fichier entier en mémoire.

Un "fragment" est délimité par un nom d'élément racine déclaré via
`addFragmentRootElements(...)`. Quand le reader rencontre la balise ouvrante de cet
élément, il met le sous-arbre en tampon jusqu'à la balise fermante correspondante, passe
le fragment au `Unmarshaller` configuré (ici, `Jaxb2Marshaller`), et retourne l'objet
désérialisé comme un item :

```java
@Bean
@StepScope
public StaxEventItemReader<TimesheetXmlRow> timesheetXmlItemReader(
        @Value("${payroll.import.xml-path}") Resource xmlResource) {
    Jaxb2Marshaller unmarshaller = new Jaxb2Marshaller();
    unmarshaller.setClassesToBeBound(TimesheetXmlRow.class);

    return new StaxEventItemReaderBuilder<TimesheetXmlRow>()
            .name("timesheetXmlItemReader")
            .resource(xmlResource)
            .addFragmentRootElements("timesheet")
            .unmarshaller(unmarshaller)
            .strict(true)
            .build();
}
```

La structure du document est :

```xml
<?xml version="1.0" encoding="UTF-8"?>
<timesheets>
    <timesheet>
        <email>alice.martin@example.com</email>
        <workDate>2026-08-03</workDate>
        <hoursWorked>8.00</hoursWorked>
    </timesheet>
    <!-- ... -->
</timesheets>
```

`<timesheets>` est la racine du document ; `<timesheet>` est la racine du fragment. Le
reader ignore `<timesheets>` et traite chaque élément `<timesheet>` comme un item. La
racine du document n'a pas besoin d'être déclarée au reader.

`@StepScope` est requis ici parce que `StaxEventItemReader` est stateful : il détient un
descripteur de fichier ouvert et une position courante dans le flux. Sans `@StepScope`,
la même instance de bean serait réutilisée entre les exécutions de step, laissant le
descripteur ouvert depuis l'exécution précédente et lisant depuis la mauvaise position.

---

## JAXB et Jaxb2Marshaller

JAXB (Jakarta XML Binding) met en correspondance des objets Java et des éléments XML via
des annotations. Deux classes de cette branche utilisent des annotations JAXB :

**`TimesheetXmlRow`** (DTO côté lecture) :
```java
@XmlRootElement(name = "timesheet")
@XmlAccessorType(XmlAccessType.FIELD)
public class TimesheetXmlRow {
    @XmlElement private String email;
    @XmlElement private String workDate;
    @XmlElement private String hoursWorked;

    public TimesheetXmlRow() {} // requis par JAXB
    // ... getters et setters
}
```

**`PayrollSummaryXmlRow`** (DTO côté écriture) :
```java
@XmlRootElement(name = "payrollEntry")
@XmlAccessorType(XmlAccessType.FIELD)
public class PayrollSummaryXmlRow {
    private Long employeeId;
    // ... autres champs
    public PayrollSummaryXmlRow() {} // requis par JAXB
    public PayrollSummaryXmlRow(Long employeeId, ...) { ... } // constructeur pratique
}
```

Ces deux classes sont des classes ordinaires, pas des records Java. JAXB requiert un
constructeur public sans argument pour instancier les objets lors de la désérialisation.
Les records Java n'ont pas de constructeur sans argument (leur seul constructeur est le
constructeur canonique prenant tous les champs), ils ne peuvent donc pas être utilisés
directement comme types annotés JAXB.

`Jaxb2Marshaller` est l'adaptateur Spring sur JAXB. Il implémente à la fois `Marshaller`
(écriture) et `Unmarshaller` (lecture), c'est pourquoi une seule instance peut être
utilisée pour les deux. `setClassesToBeBound(...)` lui indique pour quelles classes
compiler un `JAXBContext`.

Quand `Jaxb2Marshaller` est créé par programmation (pas déclaré comme `@Bean`), il faut
appeler `afterPropertiesSet()` avant de l'utiliser. Spring appelle cette méthode
automatiquement sur les instances gérées comme `@Bean` ; en dehors du cycle de vie du
conteneur, l'appel est de votre responsabilité :

```java
this.marshaller = new Jaxb2Marshaller();
this.marshaller.setClassesToBeBound(PayrollSummaryXmlRow.class);
this.marshaller.afterPropertiesSet(); // construit le JAXBContext
```

---

## StaxEventItemWriter

`StaxEventItemWriter<T>` est le pendant en écriture de `StaxEventItemReader`. Il enveloppe
chaque objet dans un élément `<fragment>` (produit par le `Marshaller`) et les écrit sous
une balise racine configurable, produisant un document XML valide :

```xml
<payrollSummary>
    <payrollEntry>
        <employeeId>1</employeeId>
        <email>alice.martin@example.com</email>
        <!-- ... -->
    </payrollEntry>
    <!-- ... -->
</payrollSummary>
```

`ExportPayrollSummaryXmlTasklet` pilote le writer manuellement parce que le step est un
`Tasklet` (le jeu de résultats entier est récupéré et écrit en un seul bloc) :

```java
StaxEventItemWriter<PayrollSummaryXmlRow> writer = new StaxEventItemWriterBuilder<PayrollSummaryXmlRow>()
        .name("payrollSummaryXmlItemWriter")
        .resource(new FileSystemResource(summaryFile))
        .marshaller(marshaller)
        .rootTagName("payrollSummary")
        .overwriteOutput(true)
        .build();

writer.open(new ExecutionContext());
try {
    writer.write(new Chunk<>(xmlRows));
} finally {
    writer.close();
}
```

`overwriteOutput(true)` rend l'export idempotent : si une tentative précédente a laissé
un fichier partiel pour la même période, la nouvelle exécution l'écrase.

---

## Réutilisation des steps existants

`aggregateHoursPerEmployee`, `flagForReview`, `calculatePayslips` et
`anomalyReviewDecider` sont déclarés comme `@Bean` dans `PayrollJobConfig`. Spring Batch
autorise le même bean `Step` à apparaître dans plusieurs définitions de `Job` : chaque
lancement crée un nouveau `StepExecution` soutenu par sa propre ligne dans
`BATCH_STEP_EXECUTION`. Il n'y a aucune interférence entre les exécutions.

`PayrollXmlJobConfig` injecte ces beans par type et par nom, comme toute autre classe
`@Configuration`, et les place dans le flow du job :

```java
@Bean
public Job monthlyPayrollXmlJob(
        JobRepository jobRepository,
        Step importTimesheetsXml,
        Step aggregateHoursPerEmployee,     // depuis PayrollJobConfig
        AnomalyReviewDecider anomalyReviewDecider,
        Step flagForReview,                 // depuis PayrollJobConfig
        Step calculatePayslips,             // depuis PayrollJobConfig
        Step exportPayrollSummaryXml) {
    return new JobBuilder("monthlyPayrollXmlJob", jobRepository)
            .start(importTimesheetsXml)
            .next(aggregateHoursPerEmployee)
            .next(anomalyReviewDecider)
                .on(AnomalyReviewDecider.REVIEW_REQUIRED.getName()).to(flagForReview)
            .from(anomalyReviewDecider)
                .on(AnomalyReviewDecider.PROCEED.getName()).to(calculatePayslips)
            .next(exportPayrollSummaryXml)
            .end()
            .build();
}
```

---

## @Qualifier et le conflit @Primary

`monthlyPayrollJob` dans `PayrollJobConfig` est annoté `@Primary`. Quand un `Job` est
injecté dans un service ou un test sans qualification, Spring le résout toujours vers
`monthlyPayrollJob`. Avec trois jobs maintenant dans le contexte (`monthlyPayrollJob`,
`monthlyPayrollXmlJob`, `payrollXmlFinalizeJob`), tout paramètre de constructeur typé
`Job` sans `@Qualifier` recevra silencieusement `monthlyPayrollJob`, même si le nom du
paramètre suggère autre chose.

`PayrollXmlJobLauncherServiceImpl` utilise `@Qualifier` sur chaque paramètre de
constructeur pour éviter cela :

```java
public PayrollXmlJobLauncherServiceImpl(
        @Qualifier("monthlyPayrollXmlJob") Job monthlyPayrollXmlJob,
        @Qualifier("payrollXmlFinalizeJob") Job payrollXmlFinalizeJob,
        JobOperator jobOperator) { ... }
```

Sans ces qualificateurs, les deux champs recevraient `monthlyPayrollJob` au démarrage,
et le flow de reprise lancerait le mauvais job silencieusement.

---

## Échappement XML dans le skip listener

`TimesheetXmlSkipListener.onSkipInProcess` reconstruit un fragment `<timesheet>` à partir
du `TimesheetXmlRow` déjà désérialisé et le stocke comme ligne brute dans
`rejected_timesheet_entries`. Parce que JAXB a décodé les entités XML à la lecture (par
exemple, `&amp;` dans le fichier source devient `&` dans l'objet Java), reconstruire le
fragment à partir des valeurs brutes décodées sans les ré-échapper produirait un XML
syntaxiquement invalide :

```java
private String toXmlFragment(TimesheetXmlRow item) {
    return "<timesheet>"
            + "<email>" + escape(item.getEmail()) + "</email>"
            + "<workDate>" + escape(item.getWorkDate()) + "</workDate>"
            + "<hoursWorked>" + escape(item.getHoursWorked()) + "</hoursWorked>"
            + "</timesheet>";
}

private String escape(String value) {
    if (value == null) return "";
    return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
}
```

Pour les rejets à la lecture (`onSkipInRead`), l'item n'est pas disponible parce que
l'analyse XML a échoué avant qu'un objet puisse être construit. Dans ce cas, le message
de l'exception est utilisé comme meilleure trace disponible : il indique généralement
le nom de l'élément, le jeton inattendu ou le numéro de ligne signalé par l'analyseur
StAX.

---

## Nouveaux endpoints

Cette branche ajoute `PayrollXmlController`, qui reflète `PayrollController`
endpoint par endpoint :

| Méthode | Chemin | Action |
|---|---|---|
| `POST` | `/api/v1/payroll/xml/runs` | Crée un `PayrollRun` et lance `monthlyPayrollXmlJob` |
| `POST` | `/api/v1/payroll/xml/runs/{id}/resume` | Reprend un run en `AWAITING_REVIEW` avec `payrollXmlFinalizeJob` |

Les deux retournent `ApiResponse<PayrollRunResponse>`. Les transitions du statut métier
(`RUNNING` -> `AWAITING_REVIEW` / `COMPLETED`) sont gérées par les mêmes listeners de
step et tasklets que ceux qui gouvernent le pipeline CSV.

---

## Stratégie de tests

La même stratégie à trois couches s'applique :

**Unitaire** (`TimesheetXmlItemProcessorTest`) - valide le processor en isolation avec un
`EmployeeRepository` mocké par Mockito : les lignes valides produisent un `TimesheetEntry`,
les heures / dates invalides / emails inconnus lèvent `InvalidTimesheetRowException`. Pas
de contexte Spring, pas de base de données.

**Unitaire** (`PayrollSummaryXmlRowTest`) - vérifie que le constructeur avec tous les
arguments positionne correctement tous les champs. Garde utile contre de futurs ajouts de
champs qui casseraient l'appel au constructeur dans le tasklet.

**Intégration** (`ImportTimesheetsXmlStepIntegrationTest`) - lance `importTimesheetsXml`
en isolation via `JobLauncherTestUtils.launchStep(...)` contre une vraie instance
PostgreSQL Testcontainers. Vérifie que 30 lignes valides sont écrites et que 3 lignes
invalides sont rejetées.

**E2E** (`MonthlyPayrollXmlJobE2ETest`) - lance le `monthlyPayrollXmlJob` complet via
`JobLauncherTestUtils.launchJob(...)`. Le XML d'exemple contient des lignes qui dépassent
le seuil d'anomalie, donc le job se termine en `AWAITING_REVIEW`, ce que le test E2E
vérifie.

Les deux classes de tests XML partagent le contexte Spring avec les classes de tests CSV
existantes, ce qui signifie qu'elles partagent le même singleton `JobLauncherTestUtils`.
Parce que `JobLauncherTestUtils` met en cache le job `@Primary` (`monthlyPayrollJob`) au
chargement du contexte, basculer vers le job XML dans un test nécessite un appel explicite
à `setJob()`, restauré dans `@AfterEach` :

```java
@BeforeEach
void setJob() {
    jobLauncherTestUtils.setJob(monthlyPayrollXmlJob);
}

@AfterEach
void restoreJob() {
    jobLauncherTestUtils.setJob(monthlyPayrollJob);
}
```

Sans la restauration `@AfterEach`, tout test CSV suivant qui s'appuie sur
`JobLauncherTestUtils` sans appeler `setJob` s'exécuterait contre le job XML et
échouerait.

---

## Fichiers clés

| Fichier | Rôle |
|---|---|
| `src/main/java/.../batch/xmlimportstep/TimesheetXmlItemReaderConfig.java` | Bean `StaxEventItemReader`, élément racine de fragment, unmarshaller JAXB |
| `src/main/java/.../batch/xmlimportstep/TimesheetXmlItemProcessor.java` | Validation et transformation, mêmes règles que le processor CSV |
| `src/main/java/.../batch/xmlimportstep/TimesheetXmlSkipListener.java` | Traçage des rejets vers `rejected_timesheet_entries` avec échappement XML |
| `src/main/java/.../batch/xmlexportstep/ExportPayrollSummaryXmlTasklet.java` | Export XML via `StaxEventItemWriter`, `PayrollRun.status = COMPLETED` |
| `src/main/java/.../batch/PayrollXmlJobConfig.java` | Câblage de `monthlyPayrollXmlJob` et `payrollXmlFinalizeJob` |
| `src/main/java/.../dto/xml/TimesheetXmlRow.java` | DTO JAXB côté lecture (classe ordinaire, pas un record) |
| `src/main/java/.../dto/xml/PayrollSummaryXmlRow.java` | DTO JAXB côté écriture (classe ordinaire, pas un record) |
| `src/main/java/.../controller/PayrollXmlController.java` | Endpoints REST pour le pipeline XML |
| `src/main/resources/sample-data/timesheets-import-sample.xml` | XML d'entrée d'exemple (30 lignes valides + 3 invalides) |
| `src/test/java/.../unit/TimesheetXmlItemProcessorTest.java` | Tests unitaires du processor |
| `src/test/java/.../unit/PayrollSummaryXmlRowTest.java` | Test unitaire du constructeur du DTO côté écriture |
| `src/test/java/.../integration/ImportTimesheetsXmlStepIntegrationTest.java` | Test d'intégration au niveau du step |
| `src/test/java/.../e2e/MonthlyPayrollXmlJobE2ETest.java` | Test de bout en bout du job |
