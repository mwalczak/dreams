# Serwer

API działa pod `https://dreams-api.walczaki.com`, na tym samym k3s co garden, w przestrzeni `dreams` ([k8s.yaml](../k8s.yaml)).

- **Wdrożenie:** po zielonym CI na `main` rusza `deploy.yml`. Po wdrożeniu sprawdza, że `http` prowadzi na `https`, że prywatne
  adresy bez sesji odpowiadają `401`, robi kopię bazy i odtwarza ją próbnie do osobnej bazy.
- **Sekrety repozytorium:** `VPS_HOST`, `VPS_SSH_KEY`, `GOOGLE_CLIENT_ID` i `ALLOWED_EMAILS`, czyli adresy, które mogą się
  logować. Po ich zmianie trzeba uruchomić *Build and deploy* ręcznie. Usunięty adres traci wtedy dostęp od razu.
- **Tworzone raz na serwerze** i niezapisane nigdzie indziej: `dreams-db` (hasło bazy), `dreams-keys` (`KEY_SECRET` kluczy
  agentów i `BACKUP_PASSWORD` kopii) i `dreams-android-signing` (klucz podpisu aplikacji). Nie usuwaj ich.
- Do bazy mają dostęp tylko programy z przestrzeni `dreams`.

## Aplikacja

`release.yml` buduje podpisaną aplikację, gdy zmienił się katalog `android`. Najnowsza jest zawsze pod
<https://github.com/mwalczak/dreams/releases/latest/download/dreams.apk>. Logowanie Google działa tylko w niej i wymaga klienta
OAuth typu *Android*: pakiet `com.mwalczak.dreams` i odcisk SHA-1, który wypisuje ten przebieg.

## Kopie zapasowe

Co noc o 3:30 baza trafia do dwóch zaszyfrowanych repozytoriów [restic](https://restic.net):

- `/mnt/backup/dreams` na drugim dysku serwera, na wypadek pomyłki lub złej aktualizacji. Hasło (`BACKUP_PASSWORD`) jest na
  serwerze, więc po jego utracie ta kopia jest nie do odczytania.
- `dreams` w Cloudflare R2, na wypadek utraty całego serwera, o ile istnieje sekret `backup-r2`. Tworzy się go ręcznie,
  a jego hasło trzyma w menedżerze haseł, bo bez niego kopii nie da się odczytać:

```sh
kubectl -n dreams create secret generic backup-r2 \
  --from-literal=R2_URL=s3:https://<ACCOUNT_ID>.r2.cloudflarestorage.com/walczaki-backup \
  --from-literal=AWS_ACCESS_KEY_ID=… --from-literal=AWS_SECRET_ACCESS_KEY=… --from-literal=RESTIC_PASSWORD=…
```

Zostaje 14 kopii dziennych, 8 tygodniowych, 12 miesięcznych i 10 rocznych, więc usunięty sen jest w nich jeszcze długo.
*Backups* co dzień sprawdza, czy kopia powstała, a uruchomiony ręcznie robi ją od razu i odtwarza na próbę.

Odtworzenie, na serwerze:

```sh
kubectl -n dreams create job --from=cronjob/backup before-restore     # zachowaj też stan obecny
kubectl -n dreams wait --for=condition=complete job/before-restore --timeout=1h
kubectl -n dreams logs job/before-restore                             # wypisuje kopie: wybierz ID

kubectl -n dreams scale deployment/api --replicas=0
kubectl -n dreams wait --for=delete pod -l app=api
kubectl -n dreams create job --from=cronjob/restore restore --dry-run=client -o yaml |
  sed 's/value: latest/value: 1a2b3c4d/' | kubectl apply -f -         # ID; z R2 także -e 's/value: server/value: r2/'
kubectl -n dreams wait --for=condition=complete job/restore --timeout=1h
kubectl -n dreams scale deployment/api --replicas=1
kubectl -n dreams delete job before-restore restore
```
