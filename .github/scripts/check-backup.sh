# Runs on the server: makes a copy of the database and restores it into a database of its own, beside the real one.
# The repository is public, and so are these logs: nothing here prints what or how much is in the journal.
set -eu
export KUBECONFIG=$HOME/.kube/config
run="check-$(date +%s)"
k() { kubectl -n dreams "$@"; }
psql() { k exec statefulset/postgres -- psql -U dreams -v ON_ERROR_STOP=1 -tA "$@"; }
clean() {
  k delete job "$run" "$run-restore" --ignore-not-found >/dev/null
  psql -q -d postgres -c 'DROP DATABASE IF EXISTS restore_check WITH (FORCE)' >/dev/null 2>&1
}
trap clean EXIT

finish() {
  for _ in $(seq 120); do
    status=$(k get job "$1" -o jsonpath='{.status.conditions[?(@.status=="True")].type}')
    case "$status" in
      *Complete*) return 0 ;;
      *Failed*) break ;;
    esac
    sleep 5
  done
  # Containers one by one: asking for all at once gives nothing when one hasn't started.
  k get pods -l job-name="$1" -o jsonpath='{range .items[*]}{.metadata.name}{": "}{range .status.initContainerStatuses[*]}{.name}{" "}{.state}{" "}{end}{range .status.containerStatuses[*]}{.name}{" "}{.state}{end}{"\n"}{end}' || true
  k get events --field-selector type=Warning --sort-by=.lastTimestamp | grep "$1" | tail -8 || true
  for container in dump fetch restic database; do
    k logs -l job-name="$1" -c "$container" --prefix --tail=20 2>/dev/null | grep -viE 'snapshot|processed|total' || true
  done
  echo "::error::$2"
  return 1
}

k create job --from=cronjob/backup "$run" >/dev/null
finish "$run" 'The copy was not made'
echo 'The copy was made'
k logs -l job-name="$run" -c restic --tail=-1 | grep '^No copy in R2' | sed 's/^/::warning::/' || true

psql -q -d postgres -c 'DROP DATABASE IF EXISTS restore_check WITH (FORCE)' -c 'CREATE DATABASE restore_check'
k create job --from=cronjob/restore "$run-restore" --dry-run=client -o yaml |
  sed '/name: PGDATABASE/{n;s/value: dreams/value: restore_check/;}' > "/tmp/$run.yaml"
grep -q 'value: restore_check' "/tmp/$run.yaml" || { echo '::error::The restore would go to the real database'; exit 1; }
k create -f "/tmp/$run.yaml" >/dev/null
rm "/tmp/$run.yaml"
finish "$run-restore" 'The copy could not be restored'

# Records are never deleted, only emptied, so the copy has as many as there were a moment ago.
migrations='SELECT count(*) FROM _sqlx_migrations'
all='SELECT (SELECT count(*) FROM users) + (SELECT count(*) FROM records)'
[ "$(psql -d restore_check -c "$migrations")" = "$(psql -d dreams -c "$migrations")" ] &&
  [ "$(psql -d restore_check -c "$all")" -le "$(psql -d dreams -c "$all")" ] ||
  { echo '::error::The restored database differs from the real one'; exit 1; }
echo 'The copy was restored into a separate database'
