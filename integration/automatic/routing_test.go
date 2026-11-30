package mobilebridge

import (
	"context"
	"net"
	"golang.org/x/net/dns/dnsmessage"
	"net/netip"
	"testing"
	"time"
)

func TestAutomaticRouting(t *testing.T) {
	r := &autoRouter{cache: make(map[netip.Addr]routeEntry)}
	for _, v := range []struct {
		domain string
		policy domainPolicy
	}{{"live.bilivideo.com.", directRoute}, {"CHATGPT.com.", proxyRoute}, {"notbilibili.com", byAddress}} {
		if domainRoute(v.domain) != v.policy {
			t.Fatal(v.domain)
		}
	}
	for _, v := range []struct {
		ip     string
		direct bool
	}{{"223.5.5.5", true}, {"1.1.1.1", false}, {"2606:4700:4700::1111", false}} {
		if r.direct(netip.MustParseAddr(v.ip)) != v.direct {
			t.Fatal(v.ip)
		}
	}
	for _, host := range []string{"live.bilivideo.com.", "chatgpt.com."} {
		name := dnsmessage.MustNewName(host)
		q := dnsmessage.Message{Questions: []dnsmessage.Question{{Name: name, Type: dnsmessage.TypeA, Class: dnsmessage.ClassINET}}}
		query, _ := q.Pack()
		q.Response = true
		q.Answers = []dnsmessage.Resource{{Header: dnsmessage.ResourceHeader{Name: name, Type: dnsmessage.TypeA, Class: dnsmessage.ClassINET, TTL: 60}, Body: &dnsmessage.AResource{A: [4]byte{1, 1, 1, 1}}}}
		answer, _ := q.Pack()
		r.remember(query, answer)
		if r.direct(netip.MustParseAddr("1.1.1.1")) != (host == "live.bilivideo.com.") {
			t.Fatal(host)
		}
	}
}

func TestDirectDatagramClosedDuringRead(t *testing.T) {
	local, peer := net.Pipe()
	defer local.Close()
	_ = peer.Close()
	d := &directDatagram{Conn: local}
	message, err := d.Read(context.Background())
	if err == nil || len(message.Payload) != 0 {
		t.Fatal("expected closed direct socket to return an error without data")
	}
}

func TestAutomaticDirectUDP(t *testing.T) {
	server, err := net.ListenPacket("udp4", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer server.Close()
	dst := netip.MustParseAddrPort(server.LocalAddr().String())
	handler := vpnFlowHandler{auto: &autoRouter{cache: map[netip.Addr]routeEntry{
		dst.Addr(): {route: directRoute, expiry: time.Now().Add(time.Minute)},
	}}}
	ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
	defer cancel()
	assoc, err := handler.routedUDP(ctx, dst)
	if err != nil {
		t.Fatal(err)
	}
	defer assoc.Close()
	deadline, _ := ctx.Deadline()
	server.SetDeadline(deadline)
	stop := context.AfterFunc(ctx, func() { assoc.Close() })
	defer stop()
	if err := assoc.WriteTo([]byte("ping"), dst.String()); err != nil {
		t.Fatal(err)
	}
	var payload [4]byte
	n, peer, err := server.ReadFrom(payload[:])
	if err != nil || string(payload[:n]) != "ping" {
		t.Fatalf("server receive: %v", err)
	}
	if _, err = server.WriteTo([]byte("pong"), peer); err != nil {
		t.Fatal(err)
	}
	reply, err := assoc.Read(ctx)
	if err != nil || string(reply.Payload) != "pong" {
		t.Fatalf("direct reply: %v", err)
	}
}

func TestRouteCacheRefreshAtCapacity(t *testing.T) {
	r := &autoRouter{cache: make(map[netip.Addr]routeEntry)}
	now := time.Now()
	for i := 0; i < maxRouteCacheEntries; i++ {
		ip := netip.AddrFrom4([4]byte{10, 0, byte(i >> 8), byte(i)})
		r.cache[ip] = routeEntry{directRoute, now.Add(time.Minute)}
	}
	existing := netip.AddrFrom4([4]byte{10, 0, 0, 0})
	r.cache[existing] = routeEntry{directRoute, now.Add(time.Second)}
	fresh := netip.AddrFrom4([4]byte{192, 0, 2, 10})
	name := dnsmessage.MustNewName("example.cn.")
	q := dnsmessage.Message{Questions: []dnsmessage.Question{{Name: name, Type: dnsmessage.TypeA, Class: dnsmessage.ClassINET}}}
	query, err := q.Pack()
	if err != nil {
		t.Fatal(err)
	}
	q.Response = true
	for _, ip := range []netip.Addr{fresh, existing} {
		q.Answers = append(q.Answers, dnsmessage.Resource{
			Header: dnsmessage.ResourceHeader{Name: name, Type: dnsmessage.TypeA, Class: dnsmessage.ClassINET, TTL: 60},
			Body:   &dnsmessage.AResource{A: ip.As4()},
		})
	}
	answer, err := q.Pack()
	if err != nil {
		t.Fatal(err)
	}
	r.remember(query, answer)
	if got := r.cache[existing].expiry; !got.After(now.Add(30 * time.Second)) {
		t.Fatalf("existing entry was not refreshed at capacity: %v", got)
	}
	if _, ok := r.cache[fresh]; ok || len(r.cache) != maxRouteCacheEntries {
		t.Fatal("cache exceeded its capacity")
	}

	expired := netip.AddrFrom4([4]byte{10, 0, 0, 1})
	r.cache[expired] = routeEntry{directRoute, now.Add(-time.Minute)}
	r.remember(query, answer)
	if _, ok := r.cache[fresh]; !ok || len(r.cache) != maxRouteCacheEntries {
		t.Fatal("expired cache entry did not free capacity")
	}
	if _, ok := r.cache[expired]; ok {
		t.Fatal("expired entry was not removed")
	}
}
