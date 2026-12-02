# Branche : feature/parallel-processing

Cette branche bonus adapte `calculatePayslips` pour gérer un grand nombre d'employés en
l'exécutant comme un step master/worker partitionné. Chaque partition traite une tranche
indépendante de l'espace des ids d'employés, et les tranches s'exécutent de façon
concurrente sur un pool de threads.

---

## Ce que vous allez apprendre

- Ce qu'est le partitionnement dans Spring Batch, et quand l'utiliser
- Comment `Partitioner` divise le jeu de données en tranches indépendantes
- Comment `PartitionStep` (master) distribue le travail aux steps workers
- Pourquoi le partitionnement de cette branche est sécurisé pour les écritures concurrentes
- Comment mesurer la différence entre une exécution séquentielle et partitionnée

---

## Qu'est-ce que le partitionnement ?

Dans un step orienté chunk standard, tous les éléments sont traités par un seul thread
séquentiellement. Pour un petit jeu de données (5 employés), c'est suffisant. Pour un
grand jeu de données (10 000 employés), le step prend beaucoup plus de temps que nécessaire,
parce que le matériel peut exécuter plusieurs threads simultanément.

Le partitionnement résout cela en divisant le jeu de données en N tranches indépendantes
(partitions) et en exécutant chaque tranche comme un step worker distinct, en parallèle.
Le step master coordonne les workers ; chaque worker traite sa propre tranche et écrit ses
résultats indépendamment. Aucun élément n'est jamais traité par deux workers : les
partitions sont non chevauchantes par construction.

Une analogie : traiter 10 000 bulletins sur un seul thread, c'est comme un seul comptable
faisant les 10 000 à la main. Le partitionnement revient à donner à chacun des quatre
comptables une pile de 2 500, et les laisser tous travailler simultanément.

---

## EmployeePartitioner

`EmployeePartitioner` divise l'espace des ids `employees` en au plus `gridSize` tranches
contiguës et non chevauchantes :

```java
@Override
public Map<String, ExecutionContext> partition(int gridSize) {
    Long minId = employeeRepository.findMinId();
    Long maxId = employeeRepository.findMaxId();

    long targetRangeSize = (long) Math.ceil((maxId - minId + 1) / (double) gridSize);
    long start = minId;
    while (start <= maxId) {
        long end = Math.min(start + targetRangeSize - 1, maxId);
        partitions.put("partition" + partitionNumber, rangeContext(start, end));
        start = end + 1;
        partitionNumber++;
    }
    return partitions;
}
```

Chaque entrée de la map retournée est un `ExecutionContext` portant `minId` et `maxId`
pour cette partition. Seules deux requêtes sont émises : `findMinId()` et `findMaxId()`.
Le partitioner ne charge jamais les lignes d'employés - il établit uniquement les limites
d'ids, donc il reste O(1) quel que soit le nombre d'employés.

`EmployeeHoursItemReader` relit ces valeurs via
`@Value("#{stepExecutionContext['minId']}")` et filtre la requête d'agrégation sur la
plage de la partition. Chaque worker traite uniquement sa propre tranche.

---

## Câblage du PartitionStep

Dans `PayrollJobConfig`, `calculatePayslips` devient un step master/worker :

```java
@Bean
public Step calculatePayslips(JobRepository jobRepository,
        EmployeePartitioner employeePartitioner,
        Step calculatePayslipsWorker,
        TaskExecutor payslipPartitionTaskExecutor) {
    return new StepBuilder("calculatePayslips", jobRepository)
        .partitioner("calculatePayslipsWorker", employeePartitioner)
        .step(calculatePayslipsWorker)
        .taskExecutor(payslipPartitionTaskExecutor)
        .gridSize(payslipPartitionGridSize)
        .build();
}
```

`calculatePayslipsWorker` est le step orienté chunk existant (inchangé). Il est enveloppé
par le step master `calculatePayslips` de type `PartitionStep`. Les deux jobs
`monthlyPayrollJob` et `payrollFinalizeJob` dépendent déjà d'un bean `Step` nommé
`calculatePayslips` - puisque le step master est publié sous le même nom, aucun des deux
jobs ne change.

`payslipPartitionTaskExecutor` est un `ThreadPoolTaskExecutor` dédié avec une taille de
pool égale à `gridSize` (4 par défaut). Il est séparé de tout executor que Spring Boot
pourrait exposer, pour que le parallélisme de ce step soit explicite et ne soit pas
accidentellement partagé avec d'autres traitements asynchrones.

---

## Sécurité des écritures concurrentes

Chaque worker écrit des lignes `Payslip` pour un ensemble distinct d'employés (sa plage
d'ids). Les partitions sont non chevauchantes par construction, donc deux workers n'écrivent
jamais un bulletin pour le même employé dans le même cycle. Il n'y a aucun état mutable
partagé entre workers, aucun besoin de synchronisation, et aucun risque d'écritures
conflictuelles sur les mêmes lignes `Payslip`.

Chaque step worker s'exécute dans sa propre transaction. Un échec dans un worker n'annule
pas les chunks déjà committés par les autres workers.

---

## Benchmark

`CalculatePayslipsPartitioningBenchmark` est une classe de benchmark one-shot dans
`src/test/java/.../integration/`. Elle est délibérément nommée de sorte que le pattern
de détection par défaut de Maven Surefire (`Test*`, `*Test`, `*Tests`, `*TestCase`) ne la
détecte jamais, ce qui signifie qu'elle ne s'exécute jamais dans `mvn verify` ni en CI.
Elle est lancée à la demande avec :

```bash
mvn test -Dtest=CalculatePayslipsPartitioningBenchmark
```

Le benchmark génère 10 000 employés et feuilles de temps, exécute `calculatePayslips` une
fois séquentiellement et une fois avec 4 partitions, et affiche les temps écoulés. Le
résultat documenté pour le jeu de données par défaut montre un gain de performance de 3x à
4x avec 4 partitions.

Les assertions de temps écoulé sont exclues de la CI parce qu'elles sont flaky sur des
runners CI partagés. Le benchmark documente la caractéristique de performance ; ce n'est
pas un test de correction.

---

## Fichiers clés

| Fichier | Rôle |
|---|---|
| `src/main/java/.../batch/partition/EmployeePartitioner.java` | Divise l'espace des ids en tranches |
| `src/main/java/.../batch/PayrollJobConfig.java` | Câblage du PartitionStep + TaskExecutor |
| `src/test/java/.../integration/CalculatePayslipsPartitioningBenchmark.java` | Benchmark de performance à la demande |
