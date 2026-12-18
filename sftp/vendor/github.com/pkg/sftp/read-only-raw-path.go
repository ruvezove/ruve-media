package sftp

// WithReadOnlyRawPathGuard filters request paths before normalization. The
// callback must not mutate shared state without synchronization.
func WithReadOnlyRawPathGuard(allow func(path string) bool) RequestServerOption {
	return func(rs *RequestServer) { rs.readOnlyRawPathGuard = allow }
}

func validateReadOnlyRaw(p requestPacket, allow func(string) bool) bool {
	switch p := p.(type) {
	case *sshFxInitPacket, *sshFxpClosePacket, *sshFxpReadPacket, *sshFxpReaddirPacket, *sshFxpFstatPacket:
		return true
	case *sshFxpOpenPacket:
		return p.Pflags == sshFxfRead && allow(p.getPath())
	case *sshFxpRealpathPacket, *sshFxpOpendirPacket, *sshFxpStatPacket, *sshFxpLstatPacket:
		return allow(p.(hasPath).getPath())
	default:
		return false
	}
}
