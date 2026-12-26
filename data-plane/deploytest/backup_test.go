package deploytest

import (
	"fmt"
	"os"
	"reflect"
	"slices"
	"strconv"
	"strings"
	"testing"

	"github.com/jevzo/ogcloud/data-plane/pkg/command"
)

// PostgreSQL archives its WAL and takes daily base backups into the backup target through the Barman Cloud plugin,
// with the seeded credentials and the chart's retention (D-0166, D-0043).
func TestPostgresBacksUpIntoTheBackupTarget(t *testing.T) {
	objects := render(t, hetznerValues)
	store := objects.find(t, "ObjectStore", "ogcloud-backups")
	if got := str(store, "spec", "configuration", "destinationPath"); got != "s3://ogcloud-backups/postgres" {
		t.Errorf("PostgreSQL backs up to %q", got)
	}
	if got := str(store, "spec", "retentionPolicy"); got != "14d" {
		t.Errorf("backups are kept for %q, want D-0043's 14d", got)
	}

	credentials := str(store, "spec", "configuration", "s3Credentials", "accessKeyId", "name")
	targets, _ := get(objects.find(t, "InfisicalStaticSecret", credentials), "spec", "targets").([]any)
	if len(targets) != 1 {
		t.Fatalf("the backup credentials go to %d Secrets, want 1", len(targets))
	}
	for key, source := range map[string]string{"ACCESS_KEY_ID": "BACKUP_S3_ACCESS_KEY", "ACCESS_SECRET_KEY": "BACKUP_S3_SECRET_KEY"} {
		if got := str(targets[0], "template", "data", key); !strings.Contains(got, "."+source+".") {
			t.Errorf("%s holds %q, want the seeded %s", key, got, source)
		}
	}

	plugins, _ := get(objects.find(t, "Cluster", "ogcloud-postgres"), "spec", "plugins").([]any)
	archives := slices.ContainsFunc(plugins, func(plugin any) bool {
		return get(plugin, "isWALArchiver") == true && str(plugin, "parameters", "barmanObjectName") == "ogcloud-backups"
	})
	if !archives {
		t.Error("PostgreSQL does not archive its WAL into the backup target")
	}

	schedule := objects.find(t, "ScheduledBackup", "ogcloud-postgres-daily")
	if str(schedule, "spec", "method") != "plugin" || str(schedule, "spec", "cluster", "name") != "ogcloud-postgres" {
		t.Error("the daily backup does not run the plugin on ogcloud-postgres")
	}
	if get(schedule, "spec", "immediate") != true {
		t.Error("a new install has no base backup until the first night, so its log alone restores nothing")
	}
	if fields := strings.Fields(str(schedule, "spec", "schedule")); len(fields) != 6 {
		t.Errorf("the schedule has %d fields; CloudNativePG's cron has six, seconds first", len(fields))
	}
}

func TestBackupsStayOffUnlessEnabled(t *testing.T) {
	objects := render(t, minikubeValues)
	if len(objects.all("ObjectStore"))+len(objects.all("ScheduledBackup")) != 0 {
		t.Error("minikube backs up without backup.enabled")
	}
	if get(objects.find(t, "Cluster", "ogcloud-postgres"), "spec", "plugins") != nil {
		t.Error("PostgreSQL loads the backup plugin without backup.enabled")
	}
}

// The template copy runs every hour (D-0336) with both buckets' credentials and the backups' retention in days (D-0166).
func TestTemplatesAreCopiedEveryHour(t *testing.T) {
	job := render(t, hetznerValues).find(t, "CronJob", "ogcloud-backup-templates")
	if schedule := str(job, "spec", "schedule"); schedule != "30 * * * *" {
		t.Errorf("the copy runs at %q, want every hour", schedule)
	}
	container := firstContainer(t, job)
	if args := stringList(get(container, "args")); !slices.Equal(args, []string{"templates"}) {
		t.Errorf("the job runs %v", args)
	}
	if image := str(container, "image"); !strings.Contains(image, "/backup:") {
		t.Errorf("the job runs image %s", image)
	}
	// A run that finds its source lost must fail for good: its second try would pass (D-0298).
	spec := get(job, "spec", "jobTemplate", "spec")
	rules, _ := get(spec, "podFailurePolicy", "rules").([]any)
	if len(rules) != 1 || str(rules[0], "action") != "FailJob" ||
		fmt.Sprint(get(rules[0], "onExitCodes", "values")) != fmt.Sprint([]int{command.FinalStatus}) ||
		str(rules[0], "onExitCodes", "containerName") != str(container, "name") {
		t.Errorf("the job tries again whatever happened: %v", rules)
	}
	if policy := str(spec, "template", "spec", "restartPolicy"); policy != "Never" {
		t.Errorf("the pod restarts its container (%s), so the job never sees why it failed", policy)
	}
	env := podEnv(t, container, nil)
	for name, want := range map[string]string{
		"OGCLOUD_BACKUP_RETENTION_DAYS":     "14",
		"OGCLOUD_BACKUP_S3_BUCKET":          "ogcloud-backups",
		"OGCLOUD_S3_ACCESS_KEY_FILE":        "/var/run/secrets/ogcloud/secrets/s3-access-key",
		"OGCLOUD_BACKUP_S3_SECRET_KEY_FILE": "/var/run/secrets/ogcloud/secrets/backup-secret-key",
		// Four fifths of its 512Mi: told all of it, Go comes so close that the kernel kills it.
		"GOMEMLIMIT": "429496729",
	} {
		if env[name] != want {
			t.Errorf("%s = %q, want %q", name, env[name], want)
		}
	}
}

// A restore recovers PostgreSQL from the backup it names, archives anew under its own server name, and copies the
// templates back after bootstrap and the bucket (T-0607).
func TestARestoreRecoversPostgresAndThenTheTemplates(t *testing.T) {
	restore := valuesFile(t, "restore: {fromServer: ogcloud-postgres}\nbackup: {serverName: ogcloud-postgres-2}\n")
	objects := render(t, hetznerValues, restore)
	cluster := objects.find(t, "Cluster", "ogcloud-postgres")
	if got := str(cluster, "spec", "bootstrap", "recovery", "source"); got != "backup" {
		t.Fatalf("PostgreSQL bootstraps from %q, want the backup", got)
	}
	if get(cluster, "spec", "bootstrap", "initdb") != nil {
		t.Error("a restored PostgreSQL still runs initdb")
	}
	// As initdb does, so the restored owner's password follows the imported root Secret (a7f6bb1).
	initdb := get(render(t, hetznerValues).find(t, "Cluster", "ogcloud-postgres"), "spec", "bootstrap", "initdb")
	recovery := get(cluster, "spec", "bootstrap", "recovery")
	for _, field := range []string{"database", "owner", "secret"} {
		if got, want := get(recovery, field), get(initdb, field); got == nil || !reflect.DeepEqual(got, want) {
			t.Errorf("recovery's %s = %v, want initdb's %v", field, got, want)
		}
	}
	sources, _ := get(cluster, "spec", "externalClusters").([]any)
	if len(sources) != 1 || str(sources[0], "plugin", "parameters", "serverName") != "ogcloud-postgres" {
		t.Errorf("the restore reads %v, want the backup archived under ogcloud-postgres", sources)
	}
	plugins, _ := get(cluster, "spec", "plugins").([]any)
	if len(plugins) != 1 || str(plugins[0], "parameters", "serverName") != "ogcloud-postgres-2" {
		t.Errorf("the restored cluster archives as %v, want ogcloud-postgres-2", plugins)
	}

	job := objects.find(t, "Job", "ogcloud-restore-templates")
	if args := stringList(get(firstContainer(t, job), "args")); !slices.Equal(args, []string{"restore-templates"}) {
		t.Errorf("the restore job runs %v", args)
	}
	// The copy waits for the restore by the name both know.
	for _, pod := range []object{job, objects.find(t, "CronJob", "ogcloud-backup-templates")} {
		if as := podEnv(t, firstContainer(t, pod), nil)["OGCLOUD_BACKUP_RESTORED_AS"]; as != "ogcloud-postgres-2" {
			t.Errorf("%s restores as %q, want the new server's name", pod.name(), as)
		}
	}
	// The cleanup waits by that name too, for the controller to look through what came back.
	config := str(objects.find(t, "ConfigMap", "ogcloud-controller"), "data", "application.yaml")
	if !strings.Contains(config, `restored-as: "ogcloud-postgres-2"`) {
		t.Errorf("the controller does not know that its cluster was restored: %s", config)
	}
	weight := func(o object) int {
		w, _ := strconv.Atoi(str(o, "metadata", "annotations", "helm.sh/hook-weight"))
		return w
	}
	if weight(job) <= weight(objects.find(t, "Job", "ogcloud-bootstrap-infisical")) {
		t.Error("templates are restored before bootstrap has synced the S3 credentials")
	}
	// A k3s install whose first attempt fails continues as upgrades (D-0159).
	if hooks := str(job, "metadata", "annotations", "helm.sh/hook"); hooks != "post-install,post-upgrade" {
		t.Errorf("the restore job runs as %q, so a k3s install that retried never restores the templates", hooks)
	}
}

func TestARestoreNeedsTheBackupTargetAndANewServerName(t *testing.T) {
	refused := func(values string, want string, args ...string) {
		t.Helper()
		if _, err := helmTemplate(t, []string{values}, args...); err == nil || !strings.Contains(err.Error(), want) {
			t.Errorf("%v rendered with %v, want %q", args, err, want)
		}
	}
	refused(hetznerValues, "archives under a new backup.serverName",
		"--set", "restore.fromServer=ogcloud-postgres", "--set", "backup.serverName=ogcloud-postgres")
	refused(minikubeValues, "set backup.enabled", "--set", "restore.fromServer=ogcloud-postgres")
}

// The CronJob's history limits keep its last failed runs for inspection; a Job TTL would delete them first.
func TestFailedTemplateCopiesStayForInspection(t *testing.T) {
	job := render(t, hetznerValues).find(t, "CronJob", "ogcloud-backup-templates")
	if ttl := get(job, "spec", "jobTemplate", "spec", "ttlSecondsAfterFinished"); ttl != nil {
		t.Errorf("finished template copies are deleted after %v s, failed ones too", ttl)
	}
	if limit := get(job, "spec", "failedJobsHistoryLimit"); limit == nil || limit == 0 {
		t.Errorf("failedJobsHistoryLimit = %v, want failed runs kept", limit)
	}
}

func TestBackupsNeedTheirTarget(t *testing.T) {
	for _, field := range []string{"bucket", "endpoint"} {
		_, err := helmTemplate(t, []string{hetznerValues}, "--set", "backup.s3."+field+"=")
		if err == nil || !strings.Contains(err.Error(), "backup.s3."+field+" is required") {
			t.Errorf("an empty backup.s3.%s rendered: %v", field, err)
		}
	}
}

// Without a target, PostgreSQL replays the whole archive, the failed migration or the deletion included (D-0336).
func TestARestoreStopsAtItsTargetTime(t *testing.T) {
	restore := func(args ...string) (rendered, error) {
		output, err := helmTemplate(t, []string{hetznerValues}, append(args, "--set", "backup.serverName=restored")...)
		if err != nil {
			return nil, err
		}
		return decodeRendered(t, output), nil
	}
	target := func(objects rendered) any {
		return get(objects.find(t, "Cluster", "ogcloud-postgres"), "spec", "bootstrap", "recovery", "recoveryTarget")
	}
	const before = "2026-12-25T10:00:00Z"
	objects, err := restore("--set", "restore.fromServer=ogcloud", "--set", "restore.targetTime="+before)
	if err != nil {
		t.Fatal(err)
	}
	if got := str(target(objects), "targetTime"); got != before {
		t.Errorf("the restore stops at %q, want %s", got, before)
	}
	if objects, err = restore("--set", "restore.fromServer=ogcloud"); err != nil {
		t.Fatal(err)
	} else if got := target(objects); got != nil {
		t.Errorf("a restore without a time stops at %v, want the newest state", got)
	}
	for _, args := range [][]string{
		{"--set", "restore.targetTime=" + before},
		{"--set", "restore.fromServer=ogcloud", "--set", "restore.targetTime=yesterday"},
	} {
		if _, err := restore(args...); err == nil {
			t.Errorf("%v renders, want it refused", args)
		}
	}
}

// The controller watches the backups the chart makes, by the names it gives them (D-0336).
func TestTheControllerWatchesTheBackups(t *testing.T) {
	watched := func(values string) map[string]any {
		settings, _ := get(controllerSettings(t, render(t, values)), "ogcloud", "controller", "backups").(map[string]any)
		return settings
	}
	if off := watched(minikubeValues); off["enabled"] != false {
		t.Errorf("without backups the controller watches %v", off)
	}
	want := map[string]any{"enabled": true, "database-max-age": "2d", "templates-max-age": "3h"}
	if on := watched(hetznerValues); !reflect.DeepEqual(on, want) {
		t.Errorf("the controller watches %v, want %v", on, want)
	}
	source, err := os.ReadFile("../../control-plane/controller/src/main/kotlin/io/ogwars/cloud/controller/config/BackupProperties.kt")
	if err != nil {
		t.Fatal(err)
	}
	objects := render(t, hetznerValues)
	for kind, name := range map[string]string{"Cluster": "ogcloud-postgres", "CronJob": "ogcloud-backup-templates"} {
		objects.find(t, kind, name)
		if !strings.Contains(string(source), `"`+name+`"`) {
			t.Errorf("the controller does not look for the %s %s", kind, name)
		}
	}
}
