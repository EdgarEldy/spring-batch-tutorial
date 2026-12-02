# Branche : feature/core-architecture

C'est la première branche. Elle construit le fondement technique dont toutes les branches
suivantes dépendent. Aucune logique métier ne s'exécute ici : l'objectif est une
infrastructure opérationnelle - Spring Batch connecté à PostgreSQL, les migrations Flyway
appliquées, l'enveloppe HTTP en place, Docker et la CI configurés. Toute branche ultérieure
qui ajoute un step ou un endpoint s'appuie exactement sur ce que cette branche livre.

---

## Ce que vous allez apprendre

- Comment le `JobRepository` de Spring Batch se connecte à PostgreSQL, et pourquoi la
  connexion doit être rendue explicite plutôt que laissée à l'auto-configuration
- Comment gérer deux schémas de base de données distincts (métier et métadonnées Batch)
  dans une seule instance PostgreSQL via Flyway
- Comment `spring.batch.job.enabled=false` empêche les lancements accidentels de jobs au
  démarrage
- Comment construire une enveloppe de réponse HTTP cohérente avec `ApiResponse<T>`
- Comment centraliser la gestion des erreurs avec `@RestControllerAdvice`
- Comment câbler Docker Compose et la CI GitHub Actions

---

## Pourquoi étendre JdbcDefaultBatchConfiguration ?

L'auto-configuration de `spring-boot-starter-batch` configure un `JobRepository`
automatiquement. Par défaut, il tente de trouver un bean `DataSource`, mais si aucun n'est
fourni explicitement à `JdbcDefaultBatchConfiguration`, il bascule sur un store en mémoire.
Un `JobRepository` en mémoire perd tout l'historique des jobs au redémarrage : chaque
exécution ressemble à la première, la sémantique de redémarrage est cassée, et les tables
`BATCH_JOB_EXECUTION` n'existent tout simplement pas.

La solution est `BatchConfig extends JdbcDefaultBatchConfiguration` :

```java
@Configuration
public class BatchConfig extends JdbcDefaultBatchConfiguration {

    private final DataSource dataSource;

    public BatchConfig(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    @Override
    protected DataSource getDataSource() { return dataSource; }

    @Override
    protected PlatformTransactionManager getTransactionManager() {
        return new JdbcTransactionManager(dataSource);
    }
}
```

Cela fixe le `JobRepository` (pour les lectures/écritures de métadonnées) et le
`PlatformTransactionManager` (pour les transactions des steps) sur le même `DataSource`
PostgreSQL que le schéma métier. Les deux schémas vivent maintenant dans une seule base de
données, un seul pool de connexions, une seule frontière transactionnelle.

---

## Deux scripts de migration Flyway

**V1 - Schéma métier** : crée `employees`, `timesheet_entries`, `payroll_runs`,
`payslips` et `rejected_timesheet_entries`, plus un jeu fixe de cinq employés en seed.
Ces données de seed sont insérées par Flyway plutôt que par un bean `DataSeeder` parce que
ce tutoriel ne construit pas de CRUD de gestion des employés - la liste des employés est
une entrée fixe.

**V2 - Schéma de métadonnées Spring Batch** : le DDL PostgreSQL officiel fourni par Spring
Batch. L'exécuter via Flyway signifie que les tables de métadonnées sont versionnées et
créées au premier démarrage comme n'importe quelle autre migration, plutôt que d'être
créées par une auto-configuration implicite dont le comportement peut varier selon les
environnements.

> **Pourquoi ne pas utiliser `spring.batch.initialize-schema=always` ?** Cette propriété
> demande à Spring Batch d'exécuter son propre script SQL embarqué au démarrage. Utiliser
> Flyway à la place maintient tous les changements de schéma dans un seul historique
> versionné et ordonné, visible dans `git log`, soumis au même processus de revue que les
> migrations métier. Cela évite aussi une ré-initialisation silencieuse du schéma si la
> propriété est oubliée en production.

---

## spring.batch.job.enabled=false

Par défaut, Spring Batch lance tous les beans `Job` automatiquement au démarrage de
l'application. Cela signifierait qu'un cycle de paie se déclencherait à chaque redémarrage
- y compris au premier démarrage, quand il n'y a ni données ni intention d'exécuter quoi
que ce soit. Positionner `spring.batch.job.enabled=false` dans `application.yml` désactive
ce comportement. Les jobs sont toujours déclenchés explicitement : via l'API REST ou le
déclencheur cron `@Scheduled` ajouté dans `feature/export-and-scheduling`.

---

## ApiResponse et GlobalExceptionHandler

`ApiResponse<T>` est un record Java avec quatre champs : `success`, `message`, `data` et
`timestamp`. Toute réponse de tout contrôleur, succès ou erreur, est encapsulée dedans.
Cela crée un contrat cohérent : les appelants reçoivent toujours un objet JSON de même
forme, qu'importe si la requête a réussi.

`GlobalExceptionHandler` (`@RestControllerAdvice`) mappe chaque type d'exception vers un
statut HTTP et un `ApiResponse<ErrorResponse>`. Sans lui, les exceptions non gérées
fuiteraient le format d'erreur par défaut de Spring, qui mélange les détails internes du
framework avec le corps de la réponse.

---

## Docker et CI

`docker-compose.yml` démarre un conteneur PostgreSQL 16 avec un health check, et le
conteneur applicatif qui en dépend. Les identifiants de base de données sont lus depuis
des variables d'environnement via la syntaxe `${VAR:-default}`. `.env.example` est un
modèle commité ; `.env` est gitignore et contient les valeurs locales réelles.

`.github/workflows/ci.yml` exécute `mvn verify` à chaque push et pull request, en
utilisant Testcontainers pour démarrer un conteneur PostgreSQL pour les tests.
`.github/workflows/pr-checks.yml` valide chaque message de commit dans la plage de la PR
contre le pattern Conventional Commits.

---

## Fichiers clés

| Fichier | Rôle |
|---|---|
| `src/main/java/.../config/BatchConfig.java` | Fixe JobRepository + TM sur PostgreSQL |
| `src/main/java/.../dto/common/ApiResponse.java` | Record enveloppe de réponse |
| `src/main/java/.../exception/GlobalExceptionHandler.java` | Gestion centralisée des erreurs |
| `src/main/resources/application.yml` | `spring.batch.job.enabled=false` |
| `src/main/resources/db/migration/V1__init_schema.sql` | Schéma métier + seed employés |
| `src/main/resources/db/migration/V2__init_spring_batch_metadata.sql` | Schéma métadonnées Batch |
| `docker-compose.yml` | Stack de développement local |
| `.env.example` | Modèle de variables d'environnement |
| `.github/workflows/ci.yml` | Pipeline CI GitHub Actions |
