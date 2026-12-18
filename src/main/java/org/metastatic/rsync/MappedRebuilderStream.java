/*

Copyright (C) 2014 Casey Marshall

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in
all copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN
THE SOFTWARE.  */

package org.metastatic.rsync;

import java.io.File;
import java.io.IOException;

import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;


/**
 * A version of {@link RebuilderStream} that maps large files to memory
 * using the NIO API. Small files are not mapped and automatically use
 * the superclass's implementation.
 */
public class MappedRebuilderStream extends RebuilderStream
{

    // Constants and fields.
    // -----------------------------------------------------------------------

    /**
     * The default lower bound for files to map.
     */
    public static final int MAP_LIMIT = 32768;

    /**
     * The size of the map. If not specified, the entire file is mapped.
     */
    protected long mapSize;

    /**
     * The lower bound file length to map; files smaller than this will
     * not be mapped.
     */
    protected long mapLimit;

    /**
     * The mapped file, if any.
     */
    protected MappedByteBuffer mappedFile;

    /**
     * The current offset in the file where the region is mapped.
     */
    protected long mapOffset;

    // Constructors.
    // -----------------------------------------------------------------------

    /**
     * Create a new memory mapped rebuilder, with the default map limit
     * and a maximum map size of {@link java.lang.Integer#MAX_VALUE}.
     */
    public MappedRebuilderStream()
    {
        this(Integer.MAX_VALUE, MAP_LIMIT);
    }

    /**
     * Create a new memory mapped rebuilder with the given map limit and
     * a maximum map size of {@link java.lang.Integer#MAX_VALUE}.
     *
     * @param mapLimit The smallest file size to map.
     */
    public MappedRebuilderStream(long mapLimit)
    {
        this(Integer.MAX_VALUE, mapLimit);
    }

    /**
     * Create a new memory mapped rebuilder with the given map limit and
     * maximum map size.
     *
     * @param mapSize  The maximum size of map to create.
     * @param mapLimit The smallest file size to map.
     */
    public MappedRebuilderStream(long mapSize, long mapLimit)
    {
        super();
        this.mapSize = mapSize;
        this.mapLimit = mapLimit;
    }

    // Instance methods.
    // -----------------------------------------------------------------------

    public void setBasisFile(File file) throws IOException
    {
        super.setBasisFile(file);
        mappedFile = null;
        if (file != null && file.length() >= mapLimit)
        {
            mappedFile = basisFile.getChannel().map(FileChannel.MapMode.READ_ONLY,
                    0, Math.min(mapSize, file.length()));
            mapOffset = 0;
        }
    }

    public void setBasisFile(String filename) throws IOException
    {
        super.setBasisFile(filename);
        mappedFile = null;
        if (basisFile != null && basisFile.length() >= mapLimit)
        {
            mappedFile = basisFile.getChannel().map(FileChannel.MapMode.READ_ONLY,
                    0, Math.min(mapSize, basisFile.length()));
            mapOffset = 0;
        }
    }

    public void update(Delta delta) throws IOException, ListenerException
    {
        if (mappedFile == null)
        {
            super.update(delta);
        } else
        {
            RebuilderEvent event = null;
            if (delta instanceof DataBlock)
            {
                event = new RebuilderEvent(((DataBlock) delta).getData(),
                        delta.getWriteOffset());
            } else
            {
                long offset = ((Offsets) delta).getOldOffset();
                if (offset < mapOffset
                        || offset + delta.getBlockLength() > mapOffset + mappedFile.capacity())
                    remapFile(offset, delta.getBlockLength());
                byte[] buf = new byte[delta.getBlockLength()];
                mappedFile.position((int) (offset - mapOffset));
                mappedFile.get(buf);
                event = new RebuilderEvent(buf, delta.getWriteOffset());
            }
            for (RebuilderListener listener : listeners)
                listener.update(event);
        }
    }

    // Own methods.
    // -----------------------------------------------------------------------

    /**
     * Remap the file, if the block to read is not currently mapped.
     *
     * @param newOffset The offset that needs to be read.
     * @param length    The number of bytes that need to be read. The mapped
     *                  region will have this block in the middle.
     */
    private void remapFile(long newOffset, int length) throws IOException
    {
        long size = Math.max(mapSize, length);
        mapOffset = Math.max(0, newOffset - (size - length) / 2);
        mappedFile = basisFile.getChannel().map(FileChannel.MapMode.READ_ONLY,
                mapOffset, Math.min(size, basisFile.length() - mapOffset));
    }
}
