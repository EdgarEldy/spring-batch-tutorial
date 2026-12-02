# Installation et premier démarrage

Ce guide explique pas à pas comment cloner, configurer et démarrer le projet depuis zéro.
Vous disposerez d'une API de paie fonctionnelle, d'une base de données PostgreSQL hébergeant
à la fois le schéma métier et les tables de métadonnées Spring Batch, et d'une stack Docker
opérationnelle en quelques minutes.

---

## Prérequis

Installez chaque outil de la liste ci-dessous avant de continuer. La version Java est
importante : Spring Boot 4.1.x nécessite Java 17 et ne démarrera pas sur Java 8 ni Java 21
sans configuration explicite.

| Outil | Version | Comment vérifier |
|---|---|---|
| Java | 17 (LTS) | `java -version` |
| Maven | via le wrapper `./mvnw` (aucune installation nécessaire) | `./mvnw -v` |
| Docker | 24+ | `docker -v` |
| Docker Compose | 2.x (fourni avec Docker Desktop) | `docker compose version` |
| Git | toute version récente | `git --version` |

> **Pourquoi Docker ?** L'application a besoin de PostgreSQL 16 pour les données métier
> et pour les tables de métadonnées Spring Batch (`BATCH_JOB_EXECUTION`,
> `BATCH_STEP_EXECUTION`, ...). Docker Compose démarre la base de données et l'application
> ensemble en une seule commande, sans installer PostgreSQL localement.

---

## Option A - Stack complète via Docker Compose (recommandée)

Cette option construit et démarre l'application Spring Boot et PostgreSQL ensemble.

```bash
git clone https://github.com/EdgarEldy/spring-batch-tutorial.git
cd spring-batch-tutorial
cp .env.example .env          # relisez et ajustez les valeurs si nécessaire
docker compose up --build
```

Docker Compose démarre deux conteneurs :

| Conteneur | Rôle | Port |
|---|---|---|
| `app` | Application Spring Boot | 8080 |
| `db` | PostgreSQL 16 | 5432 |

L'application est prête lorsque vous voyez une ligne similaire à
`Started SpringBatchTutorialApplication in X seconds` dans les logs Docker.
Ouvrez `http://localhost:8080/swagger-ui/index.html` pour confirmer.

---

## Option B - Lancement Maven local (profil dev)

Utilisez cette option pour itérer sur le code sans reconstruire les images Docker.

**Étape 1 - Démarrer PostgreSQL :**

```bash
docker compose up db
```

**Étape 2 - Lancer l'application :**

```bash
# Linux / macOS
JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 ./mvnw spring-boot:run \
  -Dspring-boot.run.profiles=dev

# Windows (PowerShell)
$env:JAVA_HOME="C:\Program Files\Java\jdk-17"; ./mvnw spring-boot:run `
  -Dspring-boot.run.profiles=dev
```

> **Pourquoi préciser JAVA_HOME ?** Si la version Java par défaut du système est 21 ou 8,
> le wrapper Maven l'utilisera à la place. Définir `JAVA_HOME` explicitement fixe le build
> à Java 17.

Le profil `dev` active `application-dev.yml`, qui lit les paramètres de connexion à la base
de données depuis des variables d'environnement (`DB_URL`, `DB_USERNAME`, `DB_PASSWORD`)
avec des valeurs de repli correspondant au fichier `.env` local.

---

## Déclencher un cycle de paie

Aucun job ne démarre automatiquement au démarrage (`spring.batch.job.enabled=false`). Les
jobs sont toujours déclenchés explicitement via l'API REST ou le planificateur mensuel.

```bash
# Créer un cycle de paie pour janvier 2026 et lancer monthlyPayrollJob
curl -X POST http://localhost:8080/api/v1/payroll/runs \
  -H "Content-Type: application/json" \
  -d '{"periodMonth": 1, "periodYear": 2026}'

# Vérifier le statut du cycle (remplacer {id} par le payrollRunId retourné)
curl http://localhost:8080/api/v1/payroll/runs/{id}
```

Swagger UI à l'adresse `http://localhost:8080/swagger-ui/index.html` permet d'essayer
chaque endpoint sans client externe.

---

## Arrêt des services

```bash
# Arrêter les conteneurs (les données sont conservées)
docker compose down

# Arrêter les conteneurs et supprimer tous les volumes de données (repartir de zéro)
docker compose down -v
```

---

## Résolution des problèmes courants

**Le port 8080 est déjà utilisé.**
Trouvez et arrêtez le processus qui occupe le port 8080, ou modifiez `server.port` dans
`src/main/resources/application.yml`.

**Testcontainers échoue avec "Could not find a valid Docker environment".**
Testcontainers sonde `/var/run/docker.sock` par défaut. Si votre contexte Docker est
`desktop-linux`, relancez Maven avec le chemin du socket explicitement défini :

```bash
DOCKER_HOST=unix:///home/votreuser/.docker/desktop/docker.sock ./mvnw verify
```

**Erreur de migration Flyway au démarrage.**
Si vous avez modifié des fichiers de migration déjà appliqués, Flyway refusera de démarrer.
Exécutez `docker compose down -v` pour effacer le volume, ou recréez la base manuellement.

**password authentication failed for user "spring_batch_db".**
Le profil dev lit `DB_PASSWORD` depuis l'environnement avec la valeur de repli `123456`.
Vérifiez que votre fichier `.env` définit `DB_PASSWORD=123456` et que le rôle PostgreSQL
a été créé avec le même mot de passe.
