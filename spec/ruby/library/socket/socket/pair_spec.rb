require_relative '../spec_helper'
require_relative '../fixtures/classes'

describe "Socket.pair" do
  it "ensures the returned sockets are connected" do
    s1, s2 = Socket.pair(Socket::AF_UNIX, 1, 0)
    s1.puts("test")
    s2.gets.should == "test\n"
    s1.close
    s2.close
  end

  it "returns an array of two sockets" do
    begin
      s1, s2 = Socket.pair(:UNIX, :STREAM)

      s1.should.instance_of?(Socket)
      s2.should.instance_of?(Socket)
    ensure
      s1.close
      s2.close
    end
  end

  describe 'using an Integer as the 1st and 2nd argument' do
    it 'returns two Socket objects' do
      s1, s2 = Socket.pair(Socket::AF_UNIX, Socket::SOCK_STREAM)

      s1.should.instance_of?(Socket)
      s2.should.instance_of?(Socket)
      s1.close
      s2.close
    end
  end

  describe 'using a Symbol as the 1st and 2nd argument' do
    it 'returns two Socket objects' do
      s1, s2 = Socket.pair(:UNIX, :STREAM)

      s1.should.instance_of?(Socket)
      s2.should.instance_of?(Socket)
      s1.close
      s2.close
    end

    it 'raises SocketError for an unknown address family' do
      -> { Socket.pair(:CATS, :STREAM) }.should.raise(SocketError)
    end

    it 'raises SocketError for an unknown socket type' do
      -> { Socket.pair(:UNIX, :CATS) }.should.raise(SocketError)
    end
  end

  describe 'using a String as the 1st and 2nd argument' do
    it 'returns two Socket objects' do
      s1, s2 = Socket.pair('UNIX', 'STREAM')

      s1.should.instance_of?(Socket)
      s2.should.instance_of?(Socket)
      s1.close
      s2.close
    end

    it 'raises SocketError for an unknown address family' do
      -> { Socket.pair('CATS', 'STREAM') }.should.raise(SocketError)
    end

    it 'raises SocketError for an unknown socket type' do
      -> { Socket.pair('UNIX', 'CATS') }.should.raise(SocketError)
    end
  end

  describe 'using an object that responds to #to_str as the 1st and 2nd argument' do
    it 'returns two Socket objects' do
      family = mock(:family)
      type   = mock(:type)

      family.stub!(:to_str).and_return('UNIX')
      type.stub!(:to_str).and_return('STREAM')

      s1, s2 = Socket.pair(family, type)

      s1.should.instance_of?(Socket)
      s2.should.instance_of?(Socket)
      s1.close
      s2.close
    end

    it 'raises TypeError when #to_str does not return a String' do
      family = mock(:family)
      type   = mock(:type)

      family.stub!(:to_str).and_return(Socket::AF_UNIX)
      type.stub!(:to_str).and_return(Socket::SOCK_STREAM)

      -> { Socket.pair(family, type) }.should.raise(TypeError)
    end

    it 'raises SocketError for an unknown address family' do
      family = mock(:family)
      type   = mock(:type)

      family.stub!(:to_str).and_return('CATS')
      type.stub!(:to_str).and_return('STREAM')

      -> { Socket.pair(family, type) }.should.raise(SocketError)
    end

    it 'raises SocketError for an unknown socket type' do
      family = mock(:family)
      type   = mock(:type)

      family.stub!(:to_str).and_return('UNIX')
      type.stub!(:to_str).and_return('CATS')

      -> { Socket.pair(family, type) }.should.raise(SocketError)
    end
  end

  it 'accepts a custom protocol as an Integer as the 3rd argument' do
    s1, s2 = Socket.pair(:UNIX, :STREAM, Socket::IPPROTO_IP)
    s1.should.instance_of?(Socket)
    s2.should.instance_of?(Socket)
    s1.close
    s2.close
  end

  it 'connects the returned Socket objects' do
    s1, s2 = Socket.pair(:UNIX, :STREAM)
    begin
      s1.write('hello')
      s2.recv(5).should == 'hello'
    ensure
      s1.close
      s2.close
    end
  end

  it "yields the sockets, returns the block's value and closes them afterwards" do
    sockets = nil
    Socket.pair(:UNIX, :STREAM) { |s1, s2| sockets = [s1, s2]; :result }.should == :result
    sockets.map(&:closed?).should == [true, true]
  end

  it "closes the sockets when the block raises" do
    sockets = nil
    -> { Socket.pair(:UNIX, :STREAM) { |s1, s2| sockets = [s1, s2]; raise "boom" } }.should.raise(RuntimeError, "boom")
    sockets.map(&:closed?).should == [true, true]
  end

  it "does not raise when the block closes the sockets itself" do
    Socket.pair(:UNIX, :STREAM) { |s1, s2| s1.close; s2.close; :ok }.should == :ok
  end

  it "ignores a StandardError from closing a socket and still closes the other one" do
    sockets = nil
    Socket.pair(:UNIX, :STREAM) do |s1, s2|
      sockets = [s1, s2]
      def s2.close
        raise IOError, "close failed"
      end
      :result
    end.should == :result
    sockets[0].should.closed?
    $!.should == nil
  ensure
    IO.instance_method(:close).bind_call(sockets[1]) if sockets
  end

  platform_is_not :windows do
    describe 'using :UNIX and :DGRAM' do
      before :each do
        @s1, @s2 = Socket.pair(:UNIX, :DGRAM)
      end

      after :each do
        @s1&.close
        @s2&.close
      end

      it 'keeps message boundaries' do
        @s1.send("ab", 0)
        @s1.send("cd", 0)
        @s2.recv(10).should == "ab"
        @s2.recv(10).should == "cd"
      end

      it 'returns :wait_readable from #read_nonblock when no message is queued' do
        @s2.read_nonblock(5, exception: false).should == :wait_readable
      end

      it 'is not readable for IO.select while no message is queued' do
        IO.select([@s2], nil, nil, 0).should == nil
      end

      it 'is readable for IO.select once a message is queued' do
        @s1.send("abc", 0)
        IO.select([@s2], nil, nil, 2).should == [[@s2], [], []]
        @s2.read_nonblock(5).should == "abc"
      end

      it 'waits in #read until a message arrives' do
        thread = Thread.new { @s2.read(4) }
        Thread.pass until thread.stop?
        @s1.send("late", 0)
        thread.value.should == "late"
      end

      it 'still waits in #read after #read_nonblock' do
        @s2.read_nonblock(5, exception: false).should == :wait_readable
        thread = Thread.new { @s2.read(4) }
        Thread.pass until thread.stop?
        @s1.send("late", 0)
        thread.value.should == "late"
      end
    end
  end
end
