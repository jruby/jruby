require 'jruby'

# The parts of CRuby's -test-/io_buffer extension that JRuby can stand in for.
module Bug
  module IOBuffer
    def self.context = JRuby.runtime.current_context

    def self.lock(buffer) = JRuby.ref(buffer).lock(context)
    def self.unlock(buffer) = JRuby.ref(buffer).unlock(context)
    def self.free(buffer) = JRuby.ref(buffer).free(context)
    def self.free_locked(buffer) = JRuby.ref(buffer).free_locked(context)
    def self.transfer(buffer) = JRuby.ref(buffer).transfer(context)
    def self.buffer?(object) = IO::Buffer === object

    # Like the C extension, every borrowed buffer wraps the same memory.
    BORROWED_BYTES = "test".to_java_bytes

    def self.new_borrowed
      org.jruby.RubyIOBuffer.newBuffer(context, java.nio.ByteBuffer.wrap(BORROWED_BYTES), 4, IO::Buffer::EXTERNAL)
    end

    def self.new_locked(size)
      org.jruby.RubyIOBuffer.newBufferLocked(context, nil, size, IO::Buffer::INTERNAL)
    end
  end
end
