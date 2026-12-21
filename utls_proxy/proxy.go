package utlsproxy

import (
	"bufio"
	"context"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/tls"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/pem"
	"fmt"
	"io"
	"math/big"
	"net"
	"net/http"
	"strings"
	"sync"
	"time"

	utls "github.com/refraction-networking/utls"
	"golang.org/x/net/http2"
)

type profileDef struct {
	Name string
	ID   utls.ClientHelloID
}

var profiles = []profileDef{
	{Name: "Chrome_120", ID: utls.HelloChrome_120},
	{Name: "Chrome_106_Shuffle", ID: utls.HelloChrome_106_Shuffle},
	{Name: "Firefox_120", ID: utls.HelloFirefox_120},
	{Name: "Edge_106", ID: utls.HelloEdge_106},
	{Name: "IOS_14", ID: utls.HelloIOS_14},
}

var (
	mu             sync.RWMutex
	listener       net.Listener
	server         *http.Server
	currentProfile = profiles[0]
	caCert         *x509.Certificate
	caKey          *ecdsa.PrivateKey
	caPEM          string
	hostCertCache  = make(map[string]*tls.Certificate)
)

func ensureCA() error {
	if caCert != nil && caKey != nil {
		return nil
	}
	priv, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		return err
	}
	serial, _ := rand.Int(rand.Reader, new(big.Int).Lsh(big.NewInt(1), 62))
	tmpl := &x509.Certificate{
		SerialNumber: serial,
		Subject: pkix.Name{
			CommonName:   "NEXOR Local TLS Proxy CA",
			Organization: []string{"NEXOR SMS"},
		},
		NotBefore:             time.Now().Add(-1 * time.Hour),
		NotAfter:              time.Now().Add(365 * 24 * time.Hour),
		KeyUsage:              x509.KeyUsageCertSign | x509.KeyUsageCRLSign,
		BasicConstraintsValid: true,
		IsCA:                  true,
	}
	der, err := x509.CreateCertificate(rand.Reader, tmpl, tmpl, &priv.PublicKey, priv)
	if err != nil {
		return err
	}
	parsed, err := x509.ParseCertificate(der)
	if err != nil {
		return err
	}
	caCert = parsed
	caKey = priv
	caPEM = string(pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: der}))
	return nil
}

func certForHost(host string) (*tls.Certificate, error) {
	h, _, err := net.SplitHostPort(host)
	if err != nil {
		h = host
	}
	mu.RLock()
	if c, ok := hostCertCache[h]; ok {
		mu.RUnlock()
		return c, nil
	}
	mu.RUnlock()

	priv, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		return nil, err
	}
	serial, _ := rand.Int(rand.Reader, new(big.Int).Lsh(big.NewInt(1), 62))
	tmpl := &x509.Certificate{
		SerialNumber: serial,
		Subject:      pkix.Name{CommonName: h},
		DNSNames:     []string{h},
		NotBefore:    time.Now().Add(-1 * time.Hour),
		NotAfter:     time.Now().Add(30 * 24 * time.Hour),
		KeyUsage:     x509.KeyUsageDigitalSignature | x509.KeyUsageKeyEncipherment,
		ExtKeyUsage:  []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth},
	}
	der, err := x509.CreateCertificate(rand.Reader, tmpl, caCert, &priv.PublicKey, caKey)
	if err != nil {
		return nil, err
	}
	cert := &tls.Certificate{
		Certificate: [][]byte{der, caCert.Raw},
		PrivateKey:  priv,
	}
	mu.Lock()
	hostCertCache[h] = cert
	mu.Unlock()
	return cert, nil
}

// RotateTLSProfile switches the active uTLS ClientHello profile for the next cycle.
func RotateTLSProfile(seed int64) string {
	mu.Lock()
	defer mu.Unlock()
	if seed < 0 {
		seed = -seed
	}
	idx := int(seed) % len(profiles)
	currentProfile = profiles[idx]
	return currentProfile.Name
}

// GetCurrentTLSProfile returns the active TLS profile name.
func GetCurrentTLSProfile() string {
	mu.RLock()
	defer mu.RUnlock()
	return currentProfile.Name
}

// GetRootCAPEM returns the local proxy CA PEM so the app WebView can trust only it.
func GetRootCAPEM() string {
	_ = ensureCA()
	return caPEM
}

func dialUTLS(ctx context.Context, addr string) (*utls.UConn, error) {
	host, _, err := net.SplitHostPort(addr)
	if err != nil {
		host = addr
		addr = net.JoinHostPort(host, "443")
	}
	rawConn, err := (&net.Dialer{Timeout: 15 * time.Second}).DialContext(ctx, "tcp", addr)
	if err != nil {
		return nil, err
	}
	mu.RLock()
	prof := currentProfile
	mu.RUnlock()

	uConn := utls.UClient(rawConn, &utls.Config{
		ServerName:         host,
		InsecureSkipVerify: false,
	}, prof.ID)
	if err := uConn.HandshakeContext(ctx); err != nil {
		_ = rawConn.Close()
		return nil, err
	}
	return uConn, nil
}

func roundTripUTLS(ctx context.Context, host string, req *http.Request) (*http.Response, error) {
	uConn, err := dialUTLS(ctx, host)
	if err != nil {
		return nil, err
	}
	proto := uConn.ConnectionState().NegotiatedProtocol
	if proto == "h2" {
		tr2 := &http2.Transport{}
		cc, err := tr2.NewClientConn(uConn)
		if err != nil {
			_ = uConn.Close()
			return nil, err
		}
		resp, err := cc.RoundTrip(req)
		if err != nil {
			_ = cc.Close()
			return nil, err
		}
		return resp, nil
	}

	if err := req.Write(uConn); err != nil {
		_ = uConn.Close()
		return nil, err
	}
	br := bufio.NewReader(uConn)
	resp, err := http.ReadResponse(br, req)
	if err != nil {
		_ = uConn.Close()
		return nil, err
	}
	return resp, nil
}

func handleConnect(w http.ResponseWriter, r *http.Request) {
	hj, ok := w.(http.Hijacker)
	if !ok {
		http.Error(w, "Hijack unsupported", http.StatusInternalServerError)
		return
	}
	clientConn, _, err := hj.Hijack()
	if err != nil {
		return
	}
	_, _ = clientConn.Write([]byte("HTTP/1.1 200 Connection Established\r\n\r\n"))

	cert, err := certForHost(r.Host)
	if err != nil {
		_ = clientConn.Close()
		return
	}
	tlsConn := tls.Server(clientConn, &tls.Config{
		Certificates: []tls.Certificate{*cert},
		NextProtos:   []string{"http/1.1"},
	})
	if err := tlsConn.Handshake(); err != nil {
		_ = tlsConn.Close()
		return
	}
	defer tlsConn.Close()

	br := bufio.NewReader(tlsConn)

	for {
		req, err := http.ReadRequest(br)
		if err != nil {
			return
		}
		req.URL.Scheme = "https"
		req.URL.Host = r.Host
		req.RequestURI = ""
		req.Header.Del("Proxy-Connection")

		ctx, cancel := context.WithTimeout(context.Background(), 25*time.Second)
		resp, err := roundTripUTLS(ctx, r.Host, req)
		if err != nil {
			cancel()
			msg := fmt.Sprintf("HTTP/1.1 502 Bad Gateway\r\nContent-Length: %d\r\n\r\n%s", len(err.Error()), err.Error())
			_, _ = tlsConn.Write([]byte(msg))
			return
		}
		err = resp.Write(tlsConn)
		_ = resp.Body.Close()
		cancel()
		if err != nil {
			return
		}
	}
}

func handleHTTP(w http.ResponseWriter, r *http.Request) {
	outReq := r.Clone(r.Context())
	outReq.RequestURI = ""
	outReq.Header.Del("Proxy-Connection")
	resp, err := (&http.Client{Timeout: 25 * time.Second}).Do(outReq)
	if err != nil {
		http.Error(w, err.Error(), http.StatusBadGateway)
		return
	}
	defer resp.Body.Close()
	for k, vv := range resp.Header {
		for _, v := range vv {
			w.Header().Add(k, v)
		}
	}
	w.WriteHeader(resp.StatusCode)
	_, _ = io.Copy(w, resp.Body)
}

// StartProxy starts the local uTLS-rotating HTTP/HTTPS proxy on 127.0.0.1 and returns its port.
func StartProxy() (int, error) {
	mu.Lock()
	defer mu.Unlock()
	if listener != nil {
		if addr, ok := listener.Addr().(*net.TCPAddr); ok {
			return addr.Port, nil
		}
	}
	if err := ensureCA(); err != nil {
		return 0, err
	}
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		return 0, err
	}
	listener = ln
	server = &http.Server{
		Handler: http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			if strings.EqualFold(r.Method, http.MethodConnect) {
				handleConnect(w, r)
				return
			}
			handleHTTP(w, r)
		}),
	}
	go func() {
		_ = server.Serve(ln)
	}()
	return ln.Addr().(*net.TCPAddr).Port, nil
}

// StopProxy shuts down the local uTLS proxy.
func StopProxy() {
	mu.Lock()
	defer mu.Unlock()
	if server != nil {
		_ = server.Close()
		server = nil
	}
	if listener != nil {
		_ = listener.Close()
		listener = nil
	}
}
