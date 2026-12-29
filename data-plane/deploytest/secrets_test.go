package deploytest

import (
	"maps"
	"os"
	"path/filepath"
	"regexp"
	"slices"
	"strings"
	"testing"

	"github.com/jevzo/ogcloud/data-plane/bootstrap"
)

// bootstrapConfig loads the rendered bootstrap ConfigMap through the bootstrap engine's own validation.
func bootstrapConfig(t *testing.T, objects rendered) *bootstrap.Config {
	t.Helper()
	data := str(objects.find(t, "ConfigMap", "ogcloud-bootstrap"), "data", "bootstrap.yaml")
	path := filepath.Join(t.TempDir(), "bootstrap.yaml")
	if err := os.WriteFile(path, []byte(data), 0o600); err != nil {
		t.Fatal(err)
	}
	config, err := bootstrap.LoadConfig(path)
	if err != nil {
		t.Fatalf("the chart's bootstrap config: %v", err)
	}
	if err := config.ValidateInfisical(); err != nil {
		t.Fatalf("the chart's bootstrap config for the infisical stage: %v", err)
	}
	return config
}

func TestTheBootstrapConfigPassesBootstrapsOwnValidation(t *testing.T) {
	for _, values := range valueSets(t) {
		t.Run(values, func(t *testing.T) { bootstrapConfig(t, render(t, values)) })
	}
}

var infisicalKey = regexp.MustCompile(`\{\{ (?:with )?\.([A-Z0-9_]+)(?:\.Value)? \}\}`)

func TestEverySyncedSecretKeyIsOneBootstrapGenerates(t *testing.T) {
	for _, values := range valueSets(t) {
		t.Run(values, func(t *testing.T) { syncedKeysAreGenerated(t, render(t, values)) })
	}
}

func syncedKeysAreGenerated(t *testing.T, objects rendered) {
	t.Helper()
	setup := bootstrapConfig(t, objects).Infisical
	// By project slug: each sync reads one project (D-0152).
	generated := map[string][]string{}
	for _, secret := range setup.Secrets {
		project := secret.Project
		if project == "" {
			project = setup.Project
		}
		generated[project] = append(generated[project], secret.Name)
	}
	// What the seed must bring into the main project (D-0114), so bootstrap fails without it.
	generated[setup.Project] = append(generated[setup.Project], setup.Seed.RequiredKeys...)
	syncs := objects.all("InfisicalStaticSecret")
	if len(syncs) == 0 {
		t.Fatal("nothing is synced from Infisical")
	}
	for _, sync := range syncs {
		sources, _ := get(sync, "spec", "sources").([]any)
		if len(sources) != 1 {
			t.Fatalf("%s reads %d sources, want 1", sync.name(), len(sources))
		}
		project := str(sources[0], "projectSlug")
		targets, _ := get(sync, "spec", "targets").([]any)
		for _, target := range targets {
			data, _ := get(target, "template", "data").(map[string]any)
			for key, value := range data {
				matches := infisicalKey.FindAllStringSubmatch(value.(string), -1)
				if len(matches) == 0 && strings.Contains(value.(string), "{{") {
					t.Errorf("%s key %s reads nothing this test knows: %s", sync.name(), key, value)
				}
				for _, match := range matches {
					if !slices.Contains(generated[project], match[1]) {
						t.Errorf("%s key %s reads %s, which bootstrap neither generates nor seeds in project %s", sync.name(), key, match[1], project)
					}
				}
			}
		}
	}
}

// syncedInto gives the target Secret's keys with the templates the Secrets Operator fills them from.
func syncedInto(t *testing.T, objects rendered, secret string) map[string]string {
	t.Helper()
	synced := map[string]string{}
	for _, sync := range objects.all("InfisicalStaticSecret") {
		targets, _ := get(sync, "spec", "targets").([]any)
		for _, target := range targets {
			if str(target, "name") != secret {
				continue
			}
			data, _ := get(target, "template", "data").(map[string]any)
			for key, value := range data {
				synced[key], _ = value.(string)
			}
		}
	}
	return synced
}

// syncedFrom is how a Secret's key takes a secret of Infisical, and stays empty while there is none.
func syncedFrom(name string) string { return "{{ with ." + name + " }}{{ .Value }}{{ end }}" }

// The first key of each list is in use and every one is generated, synced and mounted, so a key can be replaced in three
// upgrades (D-0330). k1 keeps the name it had before there were others.
func TestTheAPIsKeysRotateThroughTheValues(t *testing.T) {
	objects := render(t, valueSets(t)[0], valuesFile(t, "api: {keys: {signing: [k2, k1], totp: [k3]}}"))
	syncedKeysAreGenerated(t, objects)
	settings := str(objects.find(t, "ConfigMap", "ogcloud-api"), "data", "application.yaml")
	for _, active := range []string{"signing:\n      active-key-id: k2\n", "totp:\n      active-key-id: k3\n"} {
		if !strings.Contains(settings, active) {
			t.Errorf("the API's settings lack %q:\n%s", active, settings)
		}
	}
	signing := map[string]string{"k1.pem": syncedFrom("API_SIGNING_KEY"), "k2.pem": syncedFrom("API_SIGNING_KEY_K2")}
	if synced := syncedInto(t, objects, "ogcloud-api-signing"); !maps.Equal(synced, signing) {
		t.Errorf("the API's signing keys come from %v, want %v", synced, signing)
	}
	totp := syncedInto(t, objects, "ogcloud-api-config")
	maps.DeleteFunc(totp, func(key, _ string) bool { return !strings.HasPrefix(key, "ogcloud.auth.totp.keys.") })
	if want := map[string]string{"ogcloud.auth.totp.keys.k3": syncedFrom("API_TOTP_KEY_K3")}; !maps.Equal(totp, want) {
		t.Errorf("the API's authenticator keys come from %v, want %v", totp, want)
	}
}

// An external S3's keys are the operator's, so bootstrap must take them from the seed; a generated pair would sit in
// another folder under the same names, which one recursive sync cannot tell apart.
func TestAnExternalS3TakesItsKeysFromTheSeed(t *testing.T) {
	s3Keys := []string{"S3_ACCESS_KEY", "S3_SECRET_KEY"}
	for _, values := range []string{chartDir + "/ci/hetzner.yaml", chartDir + "/ci/external-s3.yaml"} {
		t.Run(values, func(t *testing.T) {
			setup := bootstrapConfig(t, render(t, values)).Infisical
			for _, secret := range setup.Secrets {
				if slices.Contains(s3Keys, secret.Name) {
					t.Errorf("bootstrap generates %s for an external S3", secret.Name)
				}
			}
			for _, key := range s3Keys {
				if !slices.Contains(setup.Seed.RequiredKeys, key) {
					t.Errorf("the seed need not bring %s for an external S3", key)
				}
			}
		})
	}
}

func TestNoKeyIsBothGeneratedAndSeeded(t *testing.T) {
	for _, values := range valueSets(t) {
		t.Run(values, func(t *testing.T) {
			setup := bootstrapConfig(t, render(t, values)).Infisical
			for _, secret := range setup.Secrets {
				if slices.Contains(setup.Seed.RequiredKeys, secret.Name) {
					t.Errorf("%s is generated and also required from the seed", secret.Name)
				}
			}
		})
	}
}

// secretsTheChartAccountsFor are the Secrets something in the release creates: Infisical syncs, cert-manager
// certificates, the bootstrap root stage and plain Secrets such as the reviewer's token.
func secretsTheChartAccountsFor(t *testing.T, objects rendered) []string {
	t.Helper()
	config := bootstrapConfig(t, objects)
	names := []string{config.Infisical.IdentitiesSecret}
	for _, root := range config.RootSecrets {
		names = append(names, root.Name)
	}
	for _, sync := range objects.all("InfisicalStaticSecret") {
		targets, _ := get(sync, "spec", "targets").([]any)
		for _, target := range targets {
			names = append(names, str(target, "name"))
		}
	}
	for _, certificate := range objects.all("Certificate") {
		names = append(names, str(certificate, "spec", "secretName"))
	}
	for _, secret := range objects.all("Secret") {
		names = append(names, secret.name())
	}
	return names
}

func TestKafkaUsersTakeTheirPasswordsFromSyncedSecrets(t *testing.T) {
	objects := render(t, minikubeValues)
	known := secretsTheChartAccountsFor(t, objects)
	users := objects.all("KafkaUser")
	if len(users) == 0 {
		t.Fatal("no KafkaUsers rendered")
	}
	for _, user := range users {
		secret := str(user, "spec", "authentication", "password", "valueFrom", "secretKeyRef", "name")
		if !slices.Contains(known, secret) {
			t.Errorf("KafkaUser %s reads its password from %s, which nothing syncs", user.name(), secret)
		}
	}
}

func TestPostgresReadsOnlySecretsTheReleaseCreates(t *testing.T) {
	objects := render(t, minikubeValues)
	known := secretsTheChartAccountsFor(t, objects)
	cluster := objects.find(t, "Cluster", "ogcloud-postgres")
	used := []string{
		str(cluster, "spec", "bootstrap", "initdb", "secret", "name"),
		str(cluster, "spec", "certificates", "serverTLSSecret"),
	}
	roles, _ := get(cluster, "spec", "managed", "roles").([]any)
	for _, role := range roles {
		used = append(used, str(role, "passwordSecret", "name"))
	}
	for _, secret := range used {
		if !slices.Contains(known, secret) {
			t.Errorf("the PostgreSQL cluster reads Secret %q, which nothing in the release creates", secret)
		}
	}
}

func TestPodsReadOnlySecretsTheReleaseCreates(t *testing.T) {
	for _, values := range valueSets(t) {
		t.Run(values, func(t *testing.T) {
			objects := render(t, values)
			known := secretsTheChartAccountsFor(t, objects)
			check := func(workload object, name string) {
				if name != "" && !slices.Contains(known, name) {
					t.Errorf("%s %s reads Secret %s, which nothing in the release creates", workload.kind(), workload.name(), name)
				}
			}
			for _, workload := range objects.workloads() {
				volumes, _ := get(workload.podSpec(), "volumes").([]any)
				for _, volume := range volumes {
					check(workload, str(volume, "secret", "secretName"))
					sources, _ := get(volume, "projected", "sources").([]any)
					for _, source := range sources {
						check(workload, str(source, "secret", "name"))
					}
				}
				containers, _ := get(workload.podSpec(), "containers").([]any)
				for _, container := range containers {
					env, _ := get(container, "env").([]any)
					for _, variable := range env {
						check(workload, str(variable, "valueFrom", "secretKeyRef", "name"))
					}
				}
			}
		})
	}
}

// The Secrets Operator syncs role passwords after CloudNativePG first tried them; it retries only for Secrets
// labelled cnpg.io/reload, so without the label the roles never get their passwords.
func TestManagedRolePasswordsReloadInCloudNativePG(t *testing.T) {
	objects := render(t, minikubeValues)
	roles, _ := get(objects.find(t, "Cluster", "ogcloud-postgres"), "spec", "managed", "roles").([]any)
	if len(roles) == 0 {
		t.Fatal("PostgreSQL manages no roles")
	}
	for _, role := range roles {
		secret := str(role, "passwordSecret", "name")
		targets, _ := get(objects.find(t, "InfisicalStaticSecret", secret), "spec", "targets").([]any)
		for _, target := range targets {
			if str(target, "metadata", "labels", "cnpg.io/reload") != "true" {
				t.Errorf("role %s reads Secret %s, which is not labelled cnpg.io/reload", str(role, "name"), secret)
			}
		}
	}
}

// cert-manager renews the certificate in its Secret; the operator loads a changed Secret at once only when it is labelled.
func TestPostgresReloadsARenewedCertificate(t *testing.T) {
	objects := render(t, minikubeValues)
	secret := str(objects.find(t, "Cluster", "ogcloud-postgres"), "spec", "certificates", "serverTLSSecret")
	if got := str(objects.find(t, "Certificate", secret), "spec", "secretTemplate", "labels", "cnpg.io/reload"); got != "true" {
		t.Errorf("Secret %s is labelled cnpg.io/reload=%q", secret, got)
	}
}

// CloudNativePG 1.31 revokes CONNECT from PUBLIC on the databases it creates, so every managed role but the owner
// needs its own grant, or it cannot reach the database.
func TestManagedRolesMayConnectToTheDatabase(t *testing.T) {
	objects := render(t, minikubeValues)
	database := objects.find(t, "Database", "ogcloud")
	granted := map[string]bool{str(database, "spec", "owner"): true}
	connect, _ := get(database, "spec", "permissions", "connect").([]any)
	for _, grant := range connect {
		if str(grant, "type") != "revoke" {
			granted[str(grant, "name")] = true
		}
	}
	roles, _ := get(objects.find(t, "Cluster", "ogcloud-postgres"), "spec", "managed", "roles").([]any)
	for _, role := range roles {
		if name := str(role, "name"); !granted[name] {
			t.Errorf("role %s may not connect to database %s", name, str(database, "spec", "name"))
		}
	}
}

// Logins whose API tokens review themselves may create TokenReviews; the controller's audience-bound token is
// reviewed by the reviewer account instead, so it gets no such right (D-0167).
func TestSelfReviewingAccountsMayReviewTokens(t *testing.T) {
	objects := render(t, minikubeValues)
	setup := bootstrapConfig(t, objects).Infisical
	var want []string
	for _, identity := range append([]bootstrap.IdentitySpec{setup.BootstrapIdentity}, setup.Identities...) {
		if identity.Audience == "" {
			want = append(want, identity.ServiceAccounts...)
		}
	}
	var got []string
	subjects, _ := get(objects.find(t, "ClusterRoleBinding", "ogcloud-infisical-token-review"), "subjects").([]any)
	for _, subject := range subjects {
		got = append(got, str(subject, "namespace")+"/"+str(subject, "name"))
	}
	slices.Sort(want)
	slices.Sort(got)
	if !slices.Equal(got, want) {
		t.Errorf("accounts that review their own tokens: %v, want %v", got, want)
	}
	if slices.Contains(got, "ogcloud/ogcloud-controller") {
		t.Error("the controller's account may review tokens")
	}
}

// Bootstrap may create any Secret or ConfigMap, which Kubernetes cannot limit by name, but read, change and delete
// only those its config names: the release namespace holds every service's synced Secrets.
func TestBootstrapTouchesOnlyTheObjectsItsConfigNames(t *testing.T) {
	objects := render(t, hetznerValues)
	setup := bootstrapConfig(t, objects)
	named := map[string][]string{
		"secrets":    {setup.Infisical.BreakGlassSecret, setup.Infisical.IdentitiesSecret, setup.Infisical.Seed.Secret},
		"configmaps": {setup.Infisical.StateConfigMap},
	}
	for _, root := range setup.RootSecrets {
		named["secrets"] = append(named["secrets"], root.Name)
	}
	rules, _ := get(objects.find(t, "Role", "ogcloud-bootstrap"), "rules").([]any)
	granted := map[string]map[string][]string{}
	for _, rule := range rules {
		verbs := stringList(get(rule, "verbs"))
		names := stringList(get(rule, "resourceNames"))
		for _, resource := range stringList(get(rule, "resources")) {
			if len(names) == 0 && !slices.Equal(verbs, []string{"create"}) {
				t.Errorf("bootstrap may %v every one of %s", verbs, resource)
			}
			for _, name := range names {
				if !slices.Contains(named[resource], name) {
					t.Errorf("bootstrap may %v %s %s, which its config does not name", verbs, resource, name)
				}
				if granted[resource] == nil {
					granted[resource] = map[string][]string{}
				}
				granted[resource][name] = append(granted[resource][name], verbs...)
			}
		}
	}
	for resource, names := range named {
		for _, name := range names {
			if !slices.Contains(granted[resource][name], "get") {
				t.Errorf("bootstrap cannot read %s %s", resource, name)
			}
		}
	}
	if !slices.Contains(granted["secrets"][setup.Infisical.Seed.Secret], "delete") {
		t.Error("bootstrap cannot delete the seed after importing it (D-0114)")
	}
}

// Helm keeps every release's values in its history and the k3s path keeps them in a Secret of their own, so the seed
// is no value: the installers apply it as its own Secret, which bootstrap deletes after the import (D-0188).
func TestTheSeedIsNoChartValue(t *testing.T) {
	_, err := helmTemplate(t, []string{minikubeValues}, "--set", "bootstrap.seed.INFISICAL_ADMIN_PASSWORD=secret")
	if err == nil || !strings.Contains(err.Error(), "seed") {
		t.Errorf("bootstrap.seed was taken as a value: %v", err)
	}
	for _, values := range valueSets(t) {
		objects := render(t, values)
		seed := bootstrapConfig(t, objects).Infisical.Seed.Secret
		for _, o := range objects {
			if o.kind() == "Secret" && o.name() == seed {
				t.Errorf("%s renders the seed Secret, which only the installers apply", values)
			}
		}
	}
}

// A Deployment that reads a Secret the Secrets Operator syncs restarts when it changes, so it never keeps a value
// from before a bootstrap run (D-0239); Valkey reloads its users live instead.
func TestDeploymentsRestartWhenTheirSyncedSecretsChange(t *testing.T) {
	for _, values := range valueSets(t) {
		t.Run(values, func(t *testing.T) {
			objects := render(t, values)
			synced := map[string]bool{}
			for _, sync := range objects.all("InfisicalStaticSecret") {
				targets, _ := get(sync, "spec", "targets").([]any)
				for _, target := range targets {
					synced[str(target, "name")] = true
				}
			}
			for _, workload := range objects.all("Deployment") {
				volumes, _ := get(workload.podSpec(), "volumes").([]any)
				reads := slices.ContainsFunc(volumes, func(volume any) bool {
					return synced[str(volume, "secret", "secretName")]
				})
				reload := str(workload, "metadata", "annotations", "secrets.infisical.com/auto-reload")
				if reads && reload != "true" {
					t.Errorf("Deployment %s reads a synced Secret but does not restart when it changes", workload.name())
				}
			}
		})
	}
}
