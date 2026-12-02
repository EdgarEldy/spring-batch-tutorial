# Conventions

Ce document couvre les conventions de code, les règles de commit et les conventions de
workflow du projet utilisées tout au long du tutoriel.

---

## Conventional Commits

Tous les commits suivent le format Conventional Commits, vérifié par la CI sur chaque Pull
Request :

```
<type>(<scope>): <résumé court>

<corps expliquant le pourquoi, pas le quoi>

<footer - refs, breaking changes>
```

**Types :**

| Type | Quand |
|---|---|
| `feat` | Nouvelle fonctionnalité ou nouveau fichier |
| `fix` | Correction d'un bug |
| `refactor` | Changement de code ni fix ni feature |
| `test` | Ajout ou mise à jour de tests |
| `docs` | Documentation uniquement |
| `chore` | Outillage, config, dépendances |
| `ci` | Changements de pipeline CI |
| `style` | Formatage, sans changement de logique |
| `perf` | Amélioration des performances |

---

## Règle du commit atomique

**Un commit par fichier ajouté ou modifié.** Ne jamais grouper des fichiers non liés dans
un seul commit.

Bon :
```
feat(timesheet-import): add TimesheetItemProcessor

Validates hours_worked (> 0 and <= 24) and resolves the employee from the
CSV email column, throwing InvalidTimesheetRowException on any failure so
the importTimesheets step's skip mechanism handles the rejection rather than
aborting the entire import.
```

Mauvais :
```
feat: add timesheet import feature with entity, reader, processor and writer
```

Le corps d'un commit explique le *pourquoi* : une contrainte cachée, une décision de
conception, une alternative écartée, un bug qui existerait sans ce commit. Il ne décrit
pas ce que le code dit déjà clairement par ses noms.

---

## Javadoc obligatoire sur chaque classe

Chaque classe Java (config, entités, DTOs, contrôleurs, services, repositories, steps,
jobs, exceptions) porte un bloc Javadoc de classe :

```java
/**
 * <Une ou deux phrases décrivant ce que fait CETTE classe précisément.>
 * <p>
 * Created by Edgar Muhamyangabo on <J/M/AA>
 * Author : Edgar Muhamyangabo
 * Date : <J/M/AA>
 * Project : spring-batch-tutorial
 */
```

La description doit être spécifique à cette classe, pas une paraphrase de son nom. Date au
format `M/D/YY` sans zéro initial.

Les commentaires de méthode et de ligne ne sont ajoutés que là où le code seul ne suffit
pas à comprendre le pourquoi : une contrainte cachée, un comportement surprenant, un
contournement. Pas pour paraphraser un nom de méthode déjà clair.

---

## Contrat/implémentation pour les services

Chaque opération métier est déclarée dans une interface (`PayrollRunService`) et
implémentée dans une classe séparée (`PayrollRunServiceImpl`) sous `service/impl/`. Les
contrôleurs et les tests injectent l'interface, jamais la classe d'implémentation.
`@Transactional` et `@Service` sont placés sur l'implémentation.

---

## Pattern .env / .env.example

Les valeurs sensibles (identifiants de base de données) ne sont jamais codées en dur.
`application-dev.yml` les lit depuis des variables d'environnement avec des valeurs de
repli :

```yaml
spring:
  datasource:
    url: ${DB_URL:jdbc:postgresql://localhost:5432/spring_batch_db}
    username: ${DB_USERNAME:spring_batch_db}
    password: ${DB_PASSWORD:123456}
```

`.env.example` est commité dans le dépôt comme modèle documentant les variables requises
sans contenir de vrais identifiants. `.env` est gitignore et contient les valeurs locales
réelles. `docker-compose.yml` lit `.env` automatiquement et passe ses valeurs au conteneur
PostgreSQL (`POSTGRES_*`) et au conteneur applicatif (`DB_*`).

---

## Modèle de branches git-flow

Ce dépôt suit git-flow :

| Branche | Rôle |
|---|---|
| `master` | Historique de production. Chaque commit est une release taguée. |
| `develop` | Branche d'intégration. Reflète toujours les dernières fonctionnalités livrées. |
| `feature/*` | Une unité de travail de la spécification. |
| `release/*` | Stabilisation avant le tag. |
| `hotfix/*` | Correctif urgent sur une version publiée. |

Aucun commit n'est jamais effectué directement sur `master` ou `develop`. Chaque branche
feature se termine par une Pull Request ciblant `develop`. Les merges utilisent `--merge`
(pas squash) pour préserver l'historique atomique un-fichier-par-commit dans `develop`.

---

## Convention de nommage Spring Batch

Chaque `Job` et `Step` a un nom unique et explicite qui reflète ce qu'il fait :
`monthlyPayrollJob`, `importTimesheets`, `aggregateHoursPerEmployee`, `calculatePayslips`,
`exportPayrollSummary`. Les noms génériques comme `step1` ou `processingStep` ne sont
jamais utilisés.

Chaque exécution de job reçoit des `JobParameters` qui la rendent unique : `payrollRunId`
et `period`. Cela évite les collisions d'instance dans le `JobRepository` quand le même
job est lancé plusieurs fois pour des périodes différentes.
