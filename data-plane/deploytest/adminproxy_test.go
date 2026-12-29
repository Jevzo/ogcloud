package deploytest

import (
	"io"
	"net/http"
	"os"
	"regexp"
	"strings"
	"testing"

	"github.com/testcontainers/testcontainers-go"
	"github.com/testcontainers/testcontainers-go/network"
	"github.com/testcontainers/testcontainers-go/wait"

	"github.com/jevzo/ogcloud/data-plane/internal/testvalkey"
)

// What Infisical and Grafana hear of a request: each by the name OgCloud calls it, Infisical over TLS.
const adminStandIns = `{
	admin off
	auto_https off
}
:80 {
	respond "grafana as {host} for {header.X-Forwarded-For}"
}
:8443 {
	tls /tls/tls.crt /tls/tls.key
	respond "infisical as {host} for {header.X-Forwarded-For}"
}
`

// The chart's own Caddyfile on the Caddy the web image carries: each host reaches its UI, which still sees the host and
// the visitor people came with, and Infisical only with a certificate of the internal CA (D-0149, D-0376).
func TestTheAdminProxyPassesEachHostToItsUI(t *testing.T) {
	objects := render(t, hetznerValues)
	config := str(objects.find(t, "ConfigMap", "ogcloud-admin-proxy"), "data", "Caddyfile")
	infisical := certificateNames(t, objects, "ogcloud-infisical-tls")
	for name, test := range map[string]struct {
		issuer func(testCA) testCA
		want   string
	}{
		"with the internal CA": {func(ca testCA) testCA { return ca }, "infisical as infisical.internal.example.com for 203.0.113.7"},
		"with another CA":      {func(testCA) testCA { return newTestCA(t) }, ""},
	} {
		t.Run(name, func(t *testing.T) {
			ca := newTestCA(t)
			certificate, key := test.issuer(ca).issue(t, infisical...)
			dockerNetwork := testvalkey.Network(t)
			startCaddy(t, dockerNetwork, []string{"ogcloud-infisical.ogcloud.svc", "kube-prometheus-stack-grafana.monitoring.svc"}, map[string]string{
				"/etc/caddy/Caddyfile": adminStandIns, "/tls/tls.crt": certificate, "/tls/tls.key": key,
			}, "80/tcp")
			proxy := startCaddy(t, dockerNetwork, []string{"proxy"}, map[string]string{
				"/etc/caddy/Caddyfile": config, "/etc/ogcloud/ca/ca.crt": ca.cert,
			}, "8080/tcp")

			for host, want := range map[string]string{
				"infisical.internal.example.com": test.want,
				"grafana.internal.example.com":   "grafana as grafana.internal.example.com for 203.0.113.7",
				"cloud.example.com":              "",
			} {
				got := ask(t, proxy, host)
				if want == "" && got != "" || !strings.HasPrefix(got, want) {
					t.Errorf("%s answers %q, want %q", host, got, want)
				}
			}
		})
	}
}

// startCaddy runs the Caddy image that images/platform/Dockerfile pins and returns the address of its port.
func startCaddy(t *testing.T, dockerNetwork string, aliases []string, files map[string]string, port string) string {
	t.Helper()
	dockerfile, err := os.ReadFile("../../images/platform/Dockerfile")
	if err != nil {
		t.Fatal(err)
	}
	image := regexp.MustCompile(`(?m)^FROM (caddy:\S+) AS`).FindSubmatch(dockerfile)
	if image == nil {
		t.Fatal("images/platform/Dockerfile takes Caddy from no image")
	}
	var mounted []testcontainers.ContainerFile
	for path, content := range files {
		mounted = append(mounted, testcontainers.ContainerFile{Reader: strings.NewReader(content), ContainerFilePath: path, FileMode: 0o644})
	}
	caddy, err := testcontainers.Run(t.Context(), string(image[1]),
		testcontainers.WithFiles(mounted...),
		testcontainers.WithExposedPorts(port),
		network.WithNetwork(aliases, &testcontainers.DockerNetwork{Name: dockerNetwork}),
		testcontainers.WithWaitStrategy(wait.ForListeningPort(port)),
	)
	testcontainers.CleanupContainer(t, caddy)
	if err != nil {
		t.Fatalf("start Caddy: %v", err)
	}
	address, err := caddy.PortEndpoint(t.Context(), port, "http")
	if err != nil {
		t.Fatal(err)
	}
	return address
}

// ask returns the body of a request for host as Traefik passes it on, or nothing unless it was answered with 200.
func ask(t *testing.T, address, host string) string {
	t.Helper()
	request, err := http.NewRequestWithContext(t.Context(), http.MethodGet, address+"/", nil)
	if err != nil {
		t.Fatal(err)
	}
	request.Host = host
	request.Header.Set("X-Forwarded-For", "203.0.113.7")
	response, err := http.DefaultClient.Do(request)
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = response.Body.Close() }()
	body, err := io.ReadAll(response.Body)
	if err != nil {
		t.Fatal(err)
	}
	if response.StatusCode != http.StatusOK {
		return ""
	}
	return string(body)
}
