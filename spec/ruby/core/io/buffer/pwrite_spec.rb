require_relative '../../../spec_helper'

describe "IO::Buffer#pwrite" do
  before :each do
    @path = tmp("io_buffer_pwrite")
    File.write(@path, "abcdefgh")
    @file = File.open(@path, "r+")
    @buffer = IO::Buffer.for("XY")
  end

  after :each do
    @file.close
    rm_r @path
  end

  it "writes at the given position and returns the number of bytes written" do
    @buffer.pwrite(@file, 2).should == 2
    File.read(@path).should == "abXYefgh"
  end

  it "does not change the position of the IO" do
    @buffer.pwrite(@file, 2)
    @file.pos.should == 0
  end

  it "returns -errno for a negative position" do
    @buffer.pwrite(@file, -1).should == -Errno::EINVAL::Errno
  end

  it "returns -errno for an IO not opened for writing" do
    File.open(@path, "r") do |file|
      @buffer.pwrite(file, 0).should == -Errno::EBADF::Errno
    end
  end

  platform_is_not :windows do
    it "returns -errno for a pipe" do
      IO.pipe do |r, w|
        @buffer.pwrite(w, 0).should == -Errno::ESPIPE::Errno
      end
    end
  end
end
